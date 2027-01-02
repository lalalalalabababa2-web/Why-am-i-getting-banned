-- Ragdoll Soccer auto dribble v1 (Roblox place 106931373443671, Luau, executor with VirtualInputManager)
-- You run with the ball. When a defender closes in, this flicks the SKILLS button toward open space:
-- left or right is a chop (a 100 degree cut), up is a knock-on (push it past them).
-- It uses the game's own button: no remotes, no hooks.

local Players = game:GetService("Players")
local RunService = game:GetService("RunService")
local UserInputService = game:GetService("UserInputService")
local Input = game:GetService("VirtualInputManager")
local me = Players.LocalPlayer

local env = getgenv and getgenv() or _G
if env.__auto_dribble then
	env.__auto_dribble() -- remove an earlier copy
end

local DANGER = 8 -- studs: a defender this close always counts
local REACT = 0.35 -- seconds: and so does one who gets that close within this time
local MIN_SPEED = 11 -- the game refuses moves below 10 studs/s
local COOLDOWN = 1 -- seconds between moves
local CHOP_TURN = math.rad(100)
local EDGE = 6 -- studs to keep from the sidelines
local TOUCH_ID = 9

local field = workspace:WaitForChild("Field_Roblox", 10)
local lines = field and field:WaitForChild("FieldLines", 10)
assert(lines, "Field not found: run this inside Ragdoll Soccer")
local buttons = me:WaitForChild("PlayerGui"):WaitForChild("GameUI"):WaitForChild("Mobile"):WaitForChild("Buttons")
local skills = buttons:WaitForChild("Dribble")

local running, enabled, busy, readyAt = true, true, false, 0
local connections = {}
local say -- shows a short status on the button

------------------------------------------------------------------ pressing the button

local mode, offset = nil, Vector2.zero -- "touch" or "keys"; what to add to a screen position for a touch

local function touch(state, at)
	Input:SendTouchEvent(TOUCH_ID, state, at.X + offset.X, at.Y + offset.Y)
end

-- One tap on empty screen shows whether touches work here and whether they land shifted by the top bar.
local function calibrate()
	local aim = workspace.CurrentCamera.ViewportSize * Vector2.new(0.5, 0.35)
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
		mode, offset = "touch", aim - landed
	else
		mode = "keys"
	end
end

local FLICK = { Left = Vector2.new(-1, 0), Right = Vector2.new(1, 0), Up = Vector2.new(0, -1) }
local KEY = { Left = Enum.KeyCode.Z, Right = Enum.KeyCode.C }

local function flick(direction)
	if mode == "touch" then
		local center = skills.AbsolutePosition + skills.AbsoluteSize / 2
		local reach = FLICK[direction] * (skills.AbsoluteSize.X * 0.45)
		touch(0, center)
		task.wait(0.02)
		pcall(touch, 1, center + reach)
		task.wait(0.06)
		pcall(touch, 1, center + reach)
		task.wait(0.02)
		touch(2, center + reach) -- always lift the finger
	else
		local key = KEY[direction]
		Input:SendKeyEvent(true, key, false, game)
		task.wait(0.04)
		Input:SendKeyEvent(false, key, false, game)
	end
end

------------------------------------------------------------------ choosing a move

local function flat(v)
	return Vector3.new(v.X, 0, v.Z)
end

local function turned(v, angle) -- positive turns right, seen from above
	local c, s = math.cos(angle), math.sin(angle)
	return Vector3.new(v.X * c - v.Z * s, 0, v.X * s + v.Z * c)
end

local function defenders(character)
	local team = character:GetAttribute("Team")
	local out = {}
	for _, other in workspace:GetChildren() do
		if other:IsA("Model") and other ~= character and other:GetAttribute("DribbleId") then
			local theirs = other:GetAttribute("Team")
			local root = other:FindFirstChild("Root")
			if theirs and theirs ~= team and root and other:GetAttribute("BodyState") == "Animated" then
				table.insert(out, { at = flat(root.Position), v = flat(root.AssemblyLinearVelocity) })
			end
		end
	end
	return out
end

local function insideField(p)
	return math.abs(p.X - lines.Position.X) < lines.Size.X / 2 - EDGE
		and math.abs(p.Z - lines.Position.Z) < lines.Size.Z / 2 - EDGE
end

-- How much room there is along a route: distance to the nearest defender at three moments.
local function room(from, velocity, list)
	local least = 40
	for _, t in { 0.4, 0.7, 1 } do
		local p = from + velocity * t
		if not insideField(p) then
			return -1
		end
		for _, d in list do
			least = math.min(least, (d.at + d.v * t - p).Magnitude)
		end
	end
	return least
end

local function choose()
	local ball, character = workspace:FindFirstChild("Ball"), me.Character
	local root = character and character:FindFirstChild("Root")
	if not (ball and root) then
		return nil
	end
	local mine = character:GetAttribute("DribbleId")
	if not mine or ball:GetAttribute("Possessor") ~= mine then
		return nil
	end
	local velocity = flat(root.AssemblyLinearVelocity)
	if velocity.Magnitude < MIN_SPEED then
		return nil
	end

	local from, list, threatened = flat(root.Position), defenders(character), false
	for _, d in list do
		local gap = d.at - from
		local later = gap + (d.v - velocity) * REACT
		-- someone falling behind is no danger
		local closing = later.Magnitude < gap.Magnitude
		if gap.Magnitude < DANGER and (closing or gap:Dot(velocity) > 0) or closing and later.Magnitude < DANGER then
			threatened = true
			break
		end
	end
	if not threatened then
		return nil
	end

	local best, most = nil, room(from, velocity, list) + 2 -- a move has to beat running on
	local options = { Left = turned(velocity, -CHOP_TURN), Right = turned(velocity, CHOP_TURN) }
	if mode == "touch" then
		options.Up = velocity * 1.3
	end
	for name, route in options do
		local space = room(from, route, list)
		if space > most then
			best, most = name, space
		end
	end
	return best
end

------------------------------------------------------------------ on/off button

local gui = Instance.new("ScreenGui")
gui.Name = "HelperDribble"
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

local main
main = button("starting...", -111, 188, function()
	enabled = not enabled
	main.TextColor3 = enabled and GREEN or GRAY
	say(enabled and "on" or "off")
end)
say = function(text)
	main.Text = "Auto dribble: " .. text
end

local function stop()
	running = false
	for _, c in connections do
		c:Disconnect()
	end
	gui:Destroy()
	env.__auto_dribble = nil
end
env.__auto_dribble = stop
button("X", 81, 30, stop)

------------------------------------------------------------------ loop

calibrate()
say(mode == "touch" and "on" or "on (keys)")

local NAME = { Left = "cut left", Right = "cut right", Up = "knock-on" }

table.insert(connections, RunService.Heartbeat:Connect(function()
	if not (running and enabled) or busy or os.clock() < readyAt then
		return
	elseif mode == "touch" and not (skills.Visible and buttons.Visible) then
		return
	end
	local direction = choose()
	if not direction then
		return
	end
	busy = true
	task.spawn(function()
		local character = me.Character
		local before = character:GetAttribute("SkillMove")
		local ok, problem = pcall(flick, direction)
		task.wait(0.35)
		if not ok then
			warn("[auto dribble] " .. tostring(problem))
		end
		if running then
			-- the game sets SkillMove on the character when a move really starts
			local worked = ok and character:GetAttribute("SkillMove") ~= before
			say(worked and NAME[direction] or NAME[direction] .. " (no reply)")
		end
		readyAt = os.clock() + COOLDOWN - 0.45
		busy = false
	end)
end))
