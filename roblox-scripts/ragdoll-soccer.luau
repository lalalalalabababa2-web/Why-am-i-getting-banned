-- Ragdoll Soccer helper v1 (Roblox place 106931373443671, Luau, executor with Drawing)
-- Shows where a loose ball will go and land, warns of shots on target, and labels players.
-- It only reads positions and draws on your screen: no remotes, no hooks, no movement.

local Players = game:GetService("Players")
local RunService = game:GetService("RunService")
local me = Players.LocalPlayer

assert(Drawing, "This executor has no Drawing library")
local env = getgenv and getgenv() or _G
if env.__ragdoll_helper then
	env.__ragdoll_helper() -- remove an earlier copy
end

-- Measured from real shots
local DRAG = 0.0054 -- deceleration = DRAG * speed^2
local BOUNCE_SLIDE = 0.6 -- sideways speed kept in a bounce
local STEP = 1 / 60
local LOOK_AHEAD = 4 -- seconds
local DOTS = 30 -- most path segments drawn
local GOAL_HALF_WIDTH, GOAL_TOP = 19.5, 14

local show = { Ball = true, Shots = true, Players = true }
local connections, drawings = {}, {}

local function new(kind, props)
	local d = Drawing.new(kind)
	d.Visible = false
	for k, v in props do
		d[k] = v
	end
	table.insert(drawings, d)
	return d
end

local WHITE, YELLOW = Color3.new(1, 1, 1), Color3.fromRGB(255, 220, 60)
local RED, BLUE = Color3.fromRGB(255, 80, 80), Color3.fromRGB(90, 170, 255)

local path = {}
for i = 1, DOTS do
	path[i] = new("Line", { Color = YELLOW, Thickness = 2 })
end
local landRing = new("Circle", { Color = YELLOW, Thickness = 2, Radius = 12, NumSides = 24, Filled = false })
local landText = new("Text", { Color = YELLOW, Size = 16, Center = true, Outline = true })
local shotRing = new("Circle", { Color = RED, Thickness = 3, Radius = 14, NumSides = 24, Filled = false })
local shotText = new("Text", { Color = RED, Size = 24, Center = true, Outline = true })
local labels = {}

------------------------------------------------------------------ prediction

local field = workspace:WaitForChild("Field_Roblox", 10)
local lines = field and field:WaitForChild("FieldLines", 10)
assert(lines, "Field not found: run this inside Ragdoll Soccer")
local EAST, WEST = lines.Position.X - lines.Size.X / 2, lines.Position.X + lines.Size.X / 2
local GOAL_Z = lines.Position.Z

-- Returns the path, the first landing {position, time}, and the shot {position, time} if it is on target.
local function predict(ball)
	local gravity = ball:GetAttribute("Gravity") or 46
	local bounce = ball:GetAttribute("Bounce") or 0.7
	local rolling = ball:GetAttribute("RollingResistance") or 4.7
	local floor = ball.Size.Y / 2 + 1.04 -- height of the ball's centre on the grass
	local p, v = ball.Position, ball.AssemblyLinearVelocity
	local x, y, z, vx, vy, vz = p.X, p.Y, p.Z, v.X, v.Y, v.Z
	local points, landing, shot = { p }, nil, nil
	local every = math.ceil(LOOK_AHEAD / STEP / DOTS)

	for i = 1, LOOK_AHEAD / STEP do
		local rollingNow = y <= floor + 0.05 and math.abs(vy) < 3
		local speed = math.sqrt(vx * vx + vy * vy + vz * vz)
		if speed < 1 then
			break
		end
		local slow = DRAG * speed + (rollingNow and rolling / speed or 0)
		local keep = math.max(0, 1 - slow * STEP)
		vx, vy, vz = vx * keep, vy * keep, vz * keep
		if rollingNow then
			y, vy = floor, 0
		else
			vy -= gravity * STEP
		end
		local oldX = x
		x, y, z = x + vx * STEP, y + vy * STEP, z + vz * STEP
		if y < floor and vy < 0 then
			y = floor
			landing = landing or { Vector3.new(x, y, z), i * STEP }
			vx, vy, vz = vx * BOUNCE_SLIDE, -vy * bounce, vz * BOUNCE_SLIDE
		end
		local line = (oldX > EAST and x <= EAST) or (oldX < WEST and x >= WEST)
		if line or i % every == 0 then
			table.insert(points, Vector3.new(x, y, z))
		end
		if line then
			if math.abs(z - GOAL_Z) < GOAL_HALF_WIDTH and y < GOAL_TOP then
				shot = { Vector3.new(x, y, z), i * STEP }
			end
			break
		end
	end
	return points, landing, shot
end

------------------------------------------------------------------ drawing

local function project(position)
	local p = workspace.CurrentCamera:WorldToViewportPoint(position)
	return Vector2.new(p.X, p.Y), p.Z > 0
end

local function drawBall(ball)
	for _, line in path do
		line.Visible = false
	end
	landRing.Visible, landText.Visible, shotRing.Visible, shotText.Visible = false, false, false, false
	if not ball or (ball:GetAttribute("Possessor") or 0) ~= 0 or ball.AssemblyLinearVelocity.Magnitude < 6 then
		return
	end
	local points, landing, shot = predict(ball)

	if show.Ball then
		local from, fromOk = project(points[1])
		for i = 2, math.min(#points, DOTS + 1) do
			local to, toOk = project(points[i])
			if fromOk and toOk then
				local line = path[i - 1]
				line.From, line.To, line.Visible = from, to, true
				line.Color = shot and RED or YELLOW
			end
			from, fromOk = to, toOk
		end
		if landing then
			local at, ok = project(landing[1])
			if ok then
				landRing.Position, landRing.Visible = at, true
				landText.Position, landText.Visible = at + Vector2.new(0, 14), true
				landText.Text = string.format("lands %.1fs", landing[2])
			end
		end
	end
	if show.Shots and shot then
		local view = workspace.CurrentCamera.ViewportSize
		shotText.Position, shotText.Visible = Vector2.new(view.X / 2, view.Y * 0.2), true
		shotText.Text = string.format("SHOT ON TARGET  %.1fs", shot[2])
		local at, ok = project(shot[1])
		shotRing.Position, shotRing.Visible = at, ok
	end
end

local function drawPlayers(ball)
	local holder = ball and ball:GetAttribute("Possessor") or 0
	local myCharacter = me.Character
	local myTeam = myCharacter and myCharacter:GetAttribute("Team")
	local origin = myCharacter and myCharacter:GetPivot().Position or workspace.CurrentCamera.CFrame.Position
	for _, player in Players:GetPlayers() do
		if player ~= me then
			local label = labels[player]
			if not label then
				label = new("Text", { Size = 14, Center = true, Outline = true })
				labels[player] = label
			end
			local character = player.Character
			local team = character and character:GetAttribute("Team")
			label.Visible = false
			if show.Players and team then
				local position = character:GetPivot().Position
				local at, ok = project(position + Vector3.new(0, 5, 0))
				if ok then
					local hasBall = holder ~= 0 and character:GetAttribute("DribbleId") == holder
					label.Position, label.Visible = at, true
					label.Text = string.format("%s%s  %d", hasBall and "BALL  " or "", player.DisplayName, (position - origin).Magnitude)
					if hasBall then
						label.Color = YELLOW
					elseif myTeam then
						label.Color = team == myTeam and BLUE or RED
					else
						label.Color = team == "Blue" and BLUE or RED
					end
				end
			end
		end
	end
end

------------------------------------------------------------------ buttons

local gui = Instance.new("ScreenGui")
gui.Name = "Helper"
gui.ResetOnSpawn = false
gui.Parent = gethui and gethui() or game:GetService("CoreGui")

local bar = Instance.new("Frame")
bar.Size = UDim2.fromOffset(222, 28)
bar.Position = UDim2.new(0.5, -111, 0, 4)
bar.BackgroundTransparency = 1
bar.Parent = gui

local function button(text, x, width, onTap)
	local b = Instance.new("TextButton")
	b.Size, b.Position = UDim2.fromOffset(width, 28), UDim2.fromOffset(x, 0)
	b.BackgroundColor3, b.BackgroundTransparency = Color3.fromRGB(25, 25, 30), 0.25
	b.TextColor3, b.TextSize, b.Font, b.Text = WHITE, 13, Enum.Font.GothamBold, text
	Instance.new("UICorner").Parent = b
	b.Parent = bar
	table.insert(connections, b.Activated:Connect(function()
		onTap(b)
	end))
	return b
end

for i, name in { "Ball", "Shots", "Players" } do
	local b = button(name, (i - 1) * 64, 60, function(b)
		show[name] = not show[name]
		b.TextColor3 = show[name] and YELLOW or Color3.fromRGB(130, 130, 130)
	end)
	b.TextColor3 = YELLOW
end

local function stop()
	for _, c in connections do
		c:Disconnect()
	end
	for _, d in drawings do
		d:Remove()
	end
	gui:Destroy()
	env.__ragdoll_helper = nil
end
env.__ragdoll_helper = stop
button("X", 192, 30, stop)

------------------------------------------------------------------ loop

table.insert(connections, Players.PlayerRemoving:Connect(function(player)
	if labels[player] then
		labels[player].Visible = false
		labels[player] = nil
	end
end))

table.insert(connections, RunService.RenderStepped:Connect(function()
	local ball = workspace:FindFirstChild("Ball")
	drawBall(ball)
	drawPlayers(ball)
end))
