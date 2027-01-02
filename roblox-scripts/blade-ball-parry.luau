-- Blade Ball auto parry v2 (Roblox place 13772394625, Luau, executor with VirtualInputManager, touch screen)
-- Watches the ball and taps your own Block button just before it reaches you.
-- No remotes, no hooks. It cannot stop a kick: the server decides that.

local Players = game:GetService("Players")
local RunService = game:GetService("RunService")
local UserInputService = game:GetService("UserInputService")
local Input = game:GetService("VirtualInputManager")
local me = Players.LocalPlayer

local env = getgenv and getgenv() or _G
if env.__blade_parry then
	env.__blade_parry() -- remove an earlier copy
end

local lead = 0.35 -- seconds before contact to press (your ping is added); the - and + buttons change it
local BODY = 6 -- studs: about where the ball touches you
local RETRY = 1.3 -- seconds before pressing again while the same ball is still after you
local FINGER = 9

local balls = workspace:WaitForChild("Balls", 10)
local hotbar = me:WaitForChild("PlayerGui"):WaitForChild("Hotbar", 10)
local block = hotbar and hotbar:WaitForChild("Block", 10)
assert(balls and block, "Ball or Block button not found: run this inside Blade Ball")

local running, enabled = true, true
local connections = {}
local useKey = false -- when touches do not work: the F key
local main

local function say(text)
	local line = (useKey and "Parry(F) " or "Parry ") .. string.format("%.2f", lead) .. ": " .. text
	if main.Text ~= line then
		main.Text = line
	end
end

------------------------------------------------------------------ pressing Block

local offset = Vector2.zero -- what to add to a screen position for a touch (the top bar)

local function touch(state, at)
	Input:SendTouchEvent(FINGER, state, at.X + offset.X, at.Y + offset.Y)
end

-- One tap on empty screen shows whether touches work here and whether they land shifted.
local function calibrate()
	local aim = workspace.CurrentCamera.ViewportSize * Vector2.new(0.5, 0.3)
	local landed
	local connection = UserInputService.InputBegan:Connect(function(input)
		if input.UserInputType == Enum.UserInputType.Touch then
			local at = Vector2.new(input.Position.X, input.Position.Y)
			if math.abs(at.X - aim.X) < 5 and math.abs(at.Y - aim.Y) < 90 then
				landed = at
			end
		end
	end)
	local ok = pcall(touch, 0, aim)
	task.wait(0.1)
	pcall(touch, 2, aim)
	task.wait(0.1)
	connection:Disconnect()
	if ok and landed then
		offset = aim - landed
		return true
	end
	return false
end

local down = false
local function press()
	if down then
		return false
	end
	down = true
	local at = block.AbsolutePosition + block.AbsoluteSize / 2
	task.spawn(function()
		if useKey then
			Input:SendKeyEvent(true, Enum.KeyCode.F, false, game)
			task.wait(0.03)
			Input:SendKeyEvent(false, Enum.KeyCode.F, false, game)
		else
			pcall(touch, 0, at)
			task.wait(0.03)
			pcall(touch, 2, at) -- always lift the finger
		end
		down = false
	end)
	return true
end

------------------------------------------------------------------ watching the ball

local seen = {} -- ball -> what is known about it
local presses = 0

-- Speed the game gives the ball, or measured from its movement when the game gives none.
local function speedOf(ball, info, now)
	local at = ball.Position
	local dt = now - info.t
	if dt > 0.01 then
		local step = (at - info.at) / dt
		info.v = info.v and info.v * 0.4 + step * 0.6 or step
		info.at, info.t = at, now
	end
	local mover = ball:FindFirstChild("zoomies")
	if mover and mover:IsA("LinearVelocity") and mover.VectorVelocity.Magnitude > 1 then
		return mover.VectorVelocity
	elseif ball.AssemblyLinearVelocity.Magnitude > 1 then
		return ball.AssemblyLinearVelocity
	end
	return info.v or Vector3.new(0, 0, 0)
end

local function ballsIn(folder, out)
	local all, marked = {}, {}
	for _, ball in folder and folder:GetChildren() or {} do
		if ball:IsA("BasePart") then
			table.insert(all, ball)
			if ball:GetAttribute("realBall") then
				table.insert(marked, ball)
			end
		end
	end
	for _, ball in #marked > 0 and marked or all do -- without marks, every ball counts
		table.insert(out, ball)
	end
end

local function watch(now)
	local character = me.Character
	local root = character and character:FindFirstChild("HumanoidRootPart")
	if not root then
		say("waiting")
		return
	end
	local list = {}
	local alive = workspace:FindFirstChild("Alive")
	if alive and character.Parent == alive then
		ballsIn(balls, list)
	end
	ballsIn(workspace:FindFirstChild("TrainingBalls"), list)

	local present, mine = {}, false
	for _, ball in list do
		present[ball] = true
		local info = seen[ball]
		if not info then
			info = { at = ball.Position, t = now }
			seen[ball] = info
		end
		local v = speedOf(ball, info, now)
		local toMe = root.Position - ball.Position
		local far, speed = toMe.Magnitude, v.Magnitude
		local facing = speed > 1 and far > 0.1 and math.clamp(v:Dot(toMe) / (far * speed), -1, 1) or 0

		local target = ball:GetAttribute("target")
		local atMe
		if target ~= nil and target ~= "" then
			atMe = target == me.Name or target == me.UserId or target == character
		else
			atMe = facing > 0.9 -- no mark on the ball: go by where it flies
		end
		if atMe ~= info.atMe then
			info.atMe, info.pressedAt = atMe, nil -- a new turn allows a new press
		end
		if atMe then
			mine = true
			-- a ball that flies off to the side comes round in an arc, which is longer than the straight line
			local angle = math.acos(facing)
			local way = angle < 2 and math.max(far - BODY, 0) * (angle > 0.05 and angle / math.sin(angle) or 1) or math.huge
			local due = speed > 1 and (way <= speed * (lead + me:GetNetworkPing()) or far < BODY + 4)
			if due and (not info.pressedAt or now - info.pressedAt > RETRY) and press() then
				info.pressedAt = now
				presses += 1
			end
		end
	end
	for ball in seen do
		if not present[ball] then
			seen[ball] = nil
		end
	end
	if #list == 0 then
		say("no ball (" .. presses .. ")")
	else
		say((mine and "INCOMING (" or "on (") .. presses .. ")")
	end
end

------------------------------------------------------------------ buttons

local gui = Instance.new("ScreenGui")
gui.Name = "HelperParry"
gui.ResetOnSpawn = false
gui.Parent = gethui and gethui() or game:GetService("CoreGui")

local GREEN, GRAY = Color3.fromRGB(110, 230, 130), Color3.fromRGB(150, 150, 150)
local function button(text, x, width, onTap)
	local b = Instance.new("TextButton")
	b.Size, b.Position = UDim2.fromOffset(width, 28), UDim2.new(0.5, x, 0, 38)
	b.BackgroundColor3, b.BackgroundTransparency = Color3.fromRGB(25, 25, 30), 0.25
	b.TextColor3, b.TextSize, b.Font, b.Text = GREEN, 13, Enum.Font.GothamBold, text
	Instance.new("UICorner").Parent = b
	b.Parent = gui
	table.insert(connections, b.Activated:Connect(function()
		onTap()
	end))
	return b
end

main = button("Parry: starting...", -143, 184, function()
	enabled = not enabled
	main.TextColor3 = enabled and GREEN or GRAY
	say(enabled and "on" or "off")
end)
button("-", 45, 30, function()
	lead = math.max(0.1, lead - 0.05)
	say("later")
end)
button("+", 79, 30, function()
	lead = math.min(0.8, lead + 0.05)
	say("earlier")
end)

local function stop()
	running = false
	for _, c in connections do
		c:Disconnect()
	end
	gui:Destroy()
	env.__blade_parry = nil
end
env.__blade_parry = stop
button("X", 113, 30, stop)

------------------------------------------------------------------ loop

useKey = not calibrate()
if not running then
	return
end

local complained = false
table.insert(connections, RunService.Heartbeat:Connect(function()
	if not (running and enabled) then
		return
	end
	local ok, problem = pcall(watch, os.clock())
	if not ok and not complained then
		complained = true
		warn("[blade parry] " .. tostring(problem))
		say("error, see console")
	end
end))
