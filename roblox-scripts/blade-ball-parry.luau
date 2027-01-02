-- Blade Ball auto parry v1 (Roblox place 13772394625, Luau, executor with VirtualInputManager, touch screen)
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
local main

local function say(text)
	local line = "Parry " .. string.format("%.2f", lead) .. ": " .. text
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
		pcall(touch, 0, at)
		task.wait(0.03)
		pcall(touch, 2, at) -- always lift the finger
		down = false
	end)
	return true
end

------------------------------------------------------------------ watching the ball

local lastTarget, pressedAt = {}, {} -- per ball

local function speedOf(ball)
	local mover = ball:FindFirstChild("zoomies")
	if mover and mover:IsA("LinearVelocity") and mover.VectorVelocity.Magnitude > 1 then
		return mover.VectorVelocity
	end
	return ball.AssemblyLinearVelocity
end

local function watch(now)
	local character = me.Character
	local root = character and character:FindFirstChild("HumanoidRootPart")
	local alive = workspace:FindFirstChild("Alive")
	if not (root and alive and character.Parent == alive) then
		table.clear(lastTarget)
		table.clear(pressedAt)
		say("waiting for a round")
		return
	end

	local mine = false
	for _, ball in balls:GetChildren() do
		if ball:IsA("BasePart") and ball:GetAttribute("realBall") then
			local target = ball:GetAttribute("target")
			if target ~= lastTarget[ball] then
				lastTarget[ball], pressedAt[ball] = target, nil -- a new turn allows a new press
			end
			if target == me.Name then
				mine = true
				local toMe = root.Position - ball.Position
				local far, v = toMe.Magnitude, speedOf(ball)
				local speed = v.Magnitude
				local closing = far > 0.1 and v:Dot(toMe) / far or speed
				-- a curved ball can swing in at any moment, so count at least 60% of its speed, unless it flies away
				local rate = closing > -0.2 * speed and math.max(closing, speed * 0.6) or 0
				local window = lead + me:GetNetworkPing()
				local due = speed > 1 and (far - BODY <= rate * window or far < BODY + 4)
				local last = pressedAt[ball]
				if due and (not last or now - last > RETRY) and press() then
					pressedAt[ball] = now
				end
			end
		end
	end
	say(mine and "INCOMING" or "on")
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

if not calibrate() then
	if running then
		say("touch failed")
	end
	return
end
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
