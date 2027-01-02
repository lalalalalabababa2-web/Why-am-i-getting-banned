-- Blue Lock Rivals auto goalkeeper v1 (Roblox place 18668065416, Luau, executor with VirtualInputManager, touch screen)
-- While you are the GK it keeps you between the ball and your goal, works out where a shot will go,
-- then runs, jumps or dives to it. When you hold the ball, you are in control.
-- It walks your character and taps the game's own Dive button: no remotes, no hooks.

local Players = game:GetService("Players")
local RunService = game:GetService("RunService")
local UserInputService = game:GetService("UserInputService")
local Input = game:GetService("VirtualInputManager")
local me = Players.LocalPlayer

local env = getgenv and getgenv() or _G
if env.__auto_keeper then
	env.__auto_keeper() -- remove an earlier copy
end

local GOAL_HALF, GOAL_TOP = 23.5, 26 -- studs: a little wider than the posts, and the crossbar height
local BODY = 3.2 -- studs: how close counts as touching the ball
local REACH_UP = 5.5 -- studs above your middle you reach standing
local DIVE_REST, DIVE_COST = 3.05, 10 -- the game's cooldown and stamina price
local DELAY = 0.06 -- seconds from deciding to the dive starting
local STEP = 1 / 60
local FINGER = 9

local goals = workspace:WaitForChild("Goals", 10)
local areas = workspace:WaitForChild("PenaltyArea", 10)
local mobile = me:WaitForChild("PlayerGui"):WaitForChild("Mobile", 10)
assert(goals and areas and mobile, "Goal not found: run this inside Blue Lock Rivals")
local diveButton = mobile:WaitForChild("NoBall"):WaitForChild("Dive")

local running, enabled = true, true
local connections = {}
local useKey = false
local main

local function say(text)
	local line = "Keeper: " .. text
	if main.Text ~= line then
		main.Text = line
	end
end

local function flat(v)
	return Vector3.new(v.X, 0, v.Z)
end

------------------------------------------------------------------ pressing Dive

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

local function tapDive()
	if not diveButton.Visible then
		return false
	end
	local at = diveButton.AbsolutePosition + diveButton.AbsoluteSize / 2
	task.spawn(function()
		pcall(touch, 0, at)
		task.wait(0.02)
		pcall(touch, 2, at) -- the game dives when the finger lifts
	end)
	return true
end

------------------------------------------------------------------ where the ball goes

local GRAVITY = workspace.Gravity
local LIFT = 1.3666667 * 60 -- the game holds the ball up between heights 8 and 27
local FLOOR = 8.9 -- height of the ball's middle on the grass

-- path[i] is the ball after i steps; lowTicks is how long it has already flown low (drag grows with that)
local function predict(p, v, lowTicks, goalX, out)
	local path = {}
	for i = 1, 150 do
		local vx, vy, vz = v.X, v.Y - GRAVITY * STEP, v.Z
		if p.Y <= 18 then
			lowTicks += 1
			local keep = math.max(0, 0.999 - lowTicks / 3000)
			vx, vz = vx * keep, vz * keep
		end
		if p.Y > 8 and p.Y < 27 then
			vy += LIFT * STEP
		end
		p += Vector3.new(vx, vy, vz) * STEP
		if p.Y < FLOOR and vy < 0 then
			p = Vector3.new(p.X, FLOOR, p.Z)
			vy = -vy * 0.5
		end
		v = Vector3.new(vx, vy, vz)
		path[i] = p
		if (p.X - goalX) * out <= 0 then
			return path, true
		end
	end
	return path, false
end

local track = { ball = nil, at = nil, t = 0, low = 0, moving = false }

local function follow(ball, now)
	local at = ball.Position
	if track.ball ~= ball or not track.at or now - track.t > 0.25 then
		track = { ball = ball, at = at, t = now, low = 0, moving = false, speed = 0 }
		return
	end
	local dt = now - track.t
	if dt < 0.004 then
		return
	end
	local speed = ball.AssemblyLinearVelocity.Magnitude
	if speed > track.speed + 40 then
		track.low = 0 -- kicked again
	elseif at.Y <= 18 then
		track.low += dt * 60
	end
	-- special shots can freeze the ball in the air while it already carries its speed
	track.moving = (at - track.at).Magnitude / dt > speed * 0.35
	track.at, track.t, track.speed = at, now, speed
end

------------------------------------------------------------------ keeping goal

local function myGoal()
	local team = me.Team and me.Team.Name
	local area = team and areas:FindFirstChild(team)
	local best, nearest
	for _, goal in area and goals:GetChildren() or {} do
		local line = goal:FindFirstChild("GoalLine")
		if line then
			local far = (line.Position - area.Position).Magnitude
			if not nearest or far < nearest then
				best, nearest = line, far
			end
		end
	end
	if best then
		return best.Position, area.Position.X > best.Position.X and 1 or -1, area
	end
	return nil
end

local function holder()
	for _, player in Players:GetPlayers() do
		local body = player.Character
		local values = body and body:FindFirstChild("Values")
		local has = values and values:FindFirstChild("HasBall")
		if has and has.Value then
			return player, body:FindFirstChild("HumanoidRootPart")
		end
	end
	local bots = workspace:FindFirstChild("AI")
	for _, side in bots and bots:GetChildren() or {} do
		local bot = side:FindFirstChild("GK")
		local has = bot and bot:FindFirstChild("HasBall", true)
		if has and has.Value then
			return bot, bot:FindFirstChild("HumanoidRootPart")
		end
	end
	return nil
end

local function diveLength(t) -- studs a dive has covered after t seconds
	return t <= 0 and 0 or 75 * math.min(t, 0.16) + 35 * math.clamp(t - 0.16, 0, 0.25)
end

local wish = nil -- the direction to walk this frame
local diveAt, divingUntil, diveWay, jumpAt = -10, 0, nil, -10

local function walk(root, spot, near)
	local way = flat(spot - root.Position)
	if way.Magnitude > near then
		wish = way.Unit
	end
end

local function canDive(now)
	local stats = me:FindFirstChild("PlayerStats")
	local stamina = stats and stats:FindFirstChild("Stamina")
	return now - diveAt > DIVE_REST and (not stamina or stamina.Value > DIVE_COST)
end

local function dive(now, way)
	diveAt, divingUntil, diveWay = now, now + 0.25, way
	wish = way -- the dive goes where you are walking, so steer first
	if useKey then
		Input:SendKeyEvent(true, Enum.KeyCode.Q, false, game)
		Input:SendKeyEvent(false, Enum.KeyCode.Q, false, game)
	elseif not tapDive() then
		diveAt = -10
	end
end

-- Handles a shot. Returns false when the ball is no danger.
local function save(root, humanoid, ball, goal, out, now)
	local v = ball.AssemblyLinearVelocity
	if not track.moving or v.X * out > -12 then
		return false
	end
	local path, reaches = predict(ball.Position, v, track.low, goal.X, out)
	local last = path[#path]
	if not reaches or math.abs(last.Z - goal.Z) > GOAL_HALF or last.Y > GOAL_TOP then
		return false
	end

	-- first place you can run to in time; otherwise the place that is closest to reachable with a dive
	local me3, speed = root.Position, math.max(humanoid.WalkSpeed, 16)
	local best, bestTime, bestLack
	for i = 1, #path do
		local p, t = path[i], i * STEP
		local gap = flat(p - me3).Magnitude
		local high = p.Y - me3.Y
		if high < REACH_UP + 7 or i == #path then
			local lack = gap - BODY - speed * math.max(0, t - 0.08)
			if high <= REACH_UP and lack <= 0 then
				walk(root, p, 1)
				say("got it")
				return true
			end
			local short = gap - BODY - diveLength(t - DELAY) + math.max(0, high - REACH_UP - 2) * 1.5
			if not bestLack or short < bestLack then
				best, bestTime, bestLack = p, t, short
			end
			if short <= -2 then
				break -- an earlier touch is a safer touch
			end
		end
	end

	local way = flat(best - me3)
	local gap, high = way.Magnitude, best.Y - me3.Y
	if gap > 1 then
		wish = way.Unit
	end
	if high > REACH_UP and bestTime < 0.4 and now - jumpAt > 1 then
		jumpAt = now
		humanoid.Jump = true
	end
	-- leave as late as possible while still getting there: running meanwhile makes the dive shorter
	local need = 0
	while need < 0.42 and diveLength(need) < gap - BODY do
		need += 0.01
	end
	if gap > BODY - 1 and bestTime <= need + DELAY + 0.04 and canDive(now) then
		dive(now, gap > 0.1 and way.Unit or Vector3.new(out, 0, 0))
		say("DIVE")
	else
		say("shot coming")
	end
	return true
end

local function keep(now)
	wish = nil
	local character = me.Character
	local root = character and character:FindFirstChild("HumanoidRootPart")
	local humanoid = character and character:FindFirstChildOfClass("Humanoid")
	local values = character and character:FindFirstChild("Values")
	local goalie = values and values:FindFirstChild("Goalie")
	if not (root and humanoid and goalie and goalie.Value) then
		say("waiting (be the GK)")
		return
	end
	local mineNow = values:FindFirstChild("HasBall")
	if mineNow and mineNow.Value then
		say("your ball")
		return
	end
	local cutscene = values:FindFirstChild("InCutscene")
	if cutscene and cutscene.Value then
		say("cutscene")
		return
	end
	local goal, out, area = myGoal()
	if not goal then
		say("waiting for a team")
		return
	end
	if now < divingUntil then
		wish = diveWay
		return
	end

	local ball = workspace:FindFirstChild("Football")
	local from, loose
	if ball and ball:IsA("BasePart") then
		follow(ball, now)
		if save(root, humanoid, ball, goal, out, now) then
			return
		end
		from, loose = ball.Position, ball.AssemblyLinearVelocity.Magnitude < 45 and ball.Position.Y < 14
	else
		track.at = nil
		local _, body = holder()
		from = body and body.Position
	end
	if not from then
		walk(root, goal + Vector3.new(out * 6, 0, 0), 2)
		say("ready")
		return
	end

	-- pick up a loose ball in your box when you get there first
	local half = area.Size / 2 - Vector3.new(4, 0, 4)
	if loose and math.abs(from.X - area.Position.X) < half.X and math.abs(from.Z - area.Position.Z) < half.Z then
		local mine, theirs = flat(from - root.Position).Magnitude, math.huge
		for _, player in Players:GetPlayers() do
			local body = player ~= me and player.Team ~= me.Team and player.Character
			local other = body and body:FindFirstChild("HumanoidRootPart")
			if other then
				theirs = math.min(theirs, flat(from - other.Position).Magnitude)
			end
		end
		if mine < theirs - 3 then
			walk(root, from, 0.5)
			say("loose ball")
			return
		end
	end

	-- stand on the line from the ball to the middle of the goal, further out when the ball is further away
	local line = flat(from - goal)
	local far = line.Magnitude
	local step = math.clamp(far * 0.22, 4, 14)
	local spot = flat(goal) + (far > 1 and line.Unit or Vector3.new(out, 0, 0)) * math.min(step, far * 0.6)
	local depth = math.max((spot.X - goal.X) * out, 2.5)
	local side = math.clamp(spot.Z - goal.Z, -GOAL_HALF + 4, GOAL_HALF - 4)
	walk(root, Vector3.new(goal.X + out * depth, 0, goal.Z + side), 1.5)
	say(canDive(now) and "ready" or "ready (dive resting)")
end

------------------------------------------------------------------ on/off button

local gui = Instance.new("ScreenGui")
gui.Name = "HelperKeeper"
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

main = button("Keeper: starting...", -111, 188, function()
	enabled = not enabled
	main.TextColor3 = enabled and GREEN or GRAY
	say(enabled and "on" or "off")
end)

local WALK = "AutoKeeperWalk"
local function stop()
	running = false
	pcall(function()
		RunService:UnbindFromRenderStep(WALK)
	end)
	for _, c in connections do
		c:Disconnect()
	end
	gui:Destroy()
	env.__auto_keeper = nil
end
env.__auto_keeper = stop
button("X", 81, 30, stop)

------------------------------------------------------------------ loop

useKey = not calibrate()
if not running then
	return
end

local complained = false
-- after the game's own movement controls, so the keeper's steps win while it has somewhere to go
RunService:BindToRenderStep(WALK, Enum.RenderPriority.Last.Value, function()
	if not (running and enabled) then
		return
	end
	local ok, problem = pcall(keep, os.clock())
	if not ok then
		wish = nil
		if not complained then
			complained = true
			warn("[auto keeper] " .. tostring(problem))
		end
		say("error, see console")
	end
	if wish then
		me.Character:FindFirstChildOfClass("Humanoid"):Move(wish, false)
	end
end)
