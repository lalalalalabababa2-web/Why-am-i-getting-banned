-- Blue Lock Rivals auto goalkeeper v2 (Roblox place 18668065416, Luau, executor with VirtualInputManager, touch screen)
-- While you are the GK it keeps you between the ball and your goal, works out where a shot will go,
-- then runs, jumps or dives to it. When you hold the ball, you are in control.
-- Drag the panel anywhere. It walks your character and taps the game's own Dive button: no remotes, no hooks.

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
local BODY, TALL = 3, 3.6 -- studs: how near the ball must pass to touch you, sideways and up/down
local JUMP = 45 -- studs a second upwards at the start of a jump
local DIVE_REST, DIVE_COST = 3.05, 10 -- the game's cooldown and stamina price
local delay = 0.09 -- seconds from deciding to the dive starting; measured again on every dive
local SHADE, SHADE_FROM = 0.5, 110 -- how much to trust where the shooter is facing, and from how near
local COMMIT = 0.3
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

local slowTap = false -- hold the finger a moment, if an instant tap turns out not to work

local function tapDive()
	if not diveButton.Visible then
		return false
	end
	local at = diveButton.AbsolutePosition + diveButton.AbsoluteSize / 2
	task.spawn(function()
		pcall(touch, 0, at)
		if slowTap then
			task.wait(0.02)
		end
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
	track.still = (at - track.at).Magnitude / dt < 3 -- it may still report a speed while it lies frozen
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

-- how far and how high a dive has carried you after t seconds
local function diving(t)
	if t <= 0 then
		return 0, 0
	elseif t < 0.15 then
		return 75 * t, 40 * t - 150 * t * t
	end
	local after = t - 0.15
	local glide = math.min(after, 0.2)
	return 11 + 70 * glide - 72 * glide * glide + 23 * (after - glide), 2.6 - 5 * after - 71 * after * after
end

local wish = nil -- the direction to walk this frame
local diveAt, divingUntil, diveWay = -10, 0, nil
local shotAt, saves, held = -10, 0, false -- for the save counter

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

local checking = false

-- see how long the last dive took to start, or whether the tap did nothing
local function checkDive(root, now)
	if not checking then
		return
	end
	local after = now - diveAt
	if flat(root.AssemblyLinearVelocity).Magnitude > 45 then
		checking = false
		delay = math.clamp(delay * 0.5 + after * 0.5, 0.02, 0.18)
	elseif after > 0.25 then
		checking = false
		slowTap = not slowTap
		diveAt = -10 -- it never happened, so it is not resting either
	end
end

local function dive(now, way)
	diveAt, divingUntil, diveWay = now, now + 0.3, way
	checking = true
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

	-- the server sees you late and shows you the ball late, so aim to be early by that much
	local early = math.clamp(me:GetNetworkPing() * 2, 0, 0.2)
	local at, speed = root.Position, math.max(humanoid.WalkSpeed, 16)
	local floor = goal.Y + 3
	local lifted = math.max(0, at.Y - floor)
	local grounded = lifted < 0.6
	local rising = grounded and 0 or root.AssemblyLinearVelocity.Y
	shotAt = now

	-- 1: a place you can run to (and jump at, when the ball is high)
	local leap, leapTime
	for i, p in path do
		local t = i * STEP - early
		if t > 0 and flat(p - at).Magnitude - BODY + 0.8 <= speed * (t - 0.05) then
			local need = p.Y - floor - TALL + 0.4
			if need <= 0 and (grounded or t > 0.3) then
				walk(root, p, 0.7)
				say("got it")
				return true
			elseif need <= 6.5 and not leap then
				local up = need <= 0 and 0 or (JUMP - math.sqrt(JUMP * JUMP - 2 * GRAVITY * need)) / GRAVITY
				if t >= up or not grounded then
					leap, leapTime = p, t - up
				end
			end
		end
	end
	if leap then
		walk(root, leap, 0.7)
		if grounded and leapTime < 0.06 then
			humanoid.Jump = true
		end
		say("jumping for it")
		return true
	end

	-- 2: dive. Try starting now or a little later, with or without a jump first, and keep the closest pass.
	local function pass(way, wait, up)
		local start = wait + delay
		local nearest = math.huge
		for i, p in path do
			local t = i * STEP - early
			if t > 0 then
				local ran = speed * math.min(t, start)
				local before = math.min(t, start)
				local high = math.max(0, lifted + up * before - (up ~= 0 and GRAVITY / 2 * before * before or 0))
				local far, rise = diving(t - start)
				local body = at + way * (ran + far)
				local sideways = math.sqrt((p.X - body.X) ^ 2 + (p.Z - body.Z) ^ 2)
				local upwards = math.abs(p.Y - floor - math.max(0, high + rise))
				local miss = math.max(0, sideways - BODY) + math.max(0, upwards - TALL) + 0.08 * (sideways + upwards)
				if miss < nearest then
					nearest = miss
				end
			end
		end
		return nearest
	end

	local ready = canDive(now)
	local best, bestWay, bestWait, bestUp = math.huge, nil, 0, 0
	local nowBest, nowWay = math.huge, nil
	for i = #path, 1, -math.max(1, #path // 10) do
		local way = flat(path[i] - at)
		if way.Magnitude > 0.5 then
			way = way.Unit
			for wait = 0, 0.24, 0.04 do
				for try = 1, grounded and 2 or 1 do
					local up = try == 2 and JUMP or rising
					if try == 1 or wait > 0 then
						local miss = pass(way, wait, up)
						if wait == 0 and miss < nowBest then
							nowBest, nowWay = miss, way
						end
						if miss < best - 0.02 then
							best, bestWay, bestWait, bestUp = miss, way, wait, up
						end
					end
				end
			end
		end
	end
	if not bestWay then
		return false
	end
	if not ready then
		walk(root, last, 0.7)
		if grounded and last.Y - floor > TALL and #path * STEP - early < 0.3 then
			humanoid.Jump = true
		end
		say("shot! (dive resting)")
		return true
	end
	wish = bestWay
	-- go unless waiting is clearly better, or "in a moment" never comes
	if nowBest < 6 and nowBest <= best + COMMIT and #path * STEP - early < 0.5 then
		dive(now, nowWay)
		say("DIVE")
	else
		if grounded and bestUp > 0 then
			humanoid.Jump = true
		end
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
	local has = mineNow ~= nil and mineNow.Value
	if has and not held and now - shotAt < 1.5 then
		saves += 1
	end
	held = has
	if has then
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
	checkDive(root, now)
	if now < divingUntil and diveAt > 0 then
		wish = diveWay
		return
	end

	local ball = workspace:FindFirstChild("Football")
	local from, loose, facing
	if ball and ball:IsA("BasePart") then
		follow(ball, now)
		if save(root, humanoid, ball, goal, out, now) then
			return
		end
		from, loose = ball.Position, ball.AssemblyLinearVelocity.Magnitude < 45 and ball.Position.Y < 14
		-- the ball lies still at the shooter's feet for a moment before every kick
		local char = ball:FindFirstChild("Char")
		local shooter = char and char.Value
		local body = shooter and shooter ~= character and shooter:FindFirstChild("HumanoidRootPart")
		if body and track.still and flat(body.Position - from).Magnitude < 9 then
			facing = body.CFrame.LookVector
			loose = false
		end
	else
		track.at = nil
		local _, body = holder()
		from = body and body.Position
		facing = body and body.CFrame.LookVector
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
	local side = spot.Z - goal.Z
	-- shots leave the way the shooter faces, so lean toward where that line meets the goal
	if facing and far < SHADE_FROM and facing.X * out < -0.3 then
		local hit = from.Z + facing.Z / facing.X * (goal.X - from.X) - goal.Z
		if math.abs(hit) < GOAL_HALF + 6 then
			local there = from.Z + facing.Z / facing.X * (goal.X + out * depth - from.X) - goal.Z
			side += (there - side) * SHADE
		end
	end
	side = math.clamp(side, -GOAL_HALF + 4, GOAL_HALF - 4)
	walk(root, Vector3.new(goal.X + out * depth, 0, goal.Z + side), 1.5)
	say((canDive(now) and "ready" or "dive resting") .. " | saves " .. saves)
end

------------------------------------------------------------------ on/off button

local gui = Instance.new("ScreenGui")
gui.Name = "HelperKeeper"
gui.ResetOnSpawn = false
gui.Parent = gethui and gethui() or game:GetService("CoreGui")

local GREEN, GRAY = Color3.fromRGB(110, 230, 130), Color3.fromRGB(150, 150, 150)
local panel = Instance.new("Frame")
panel.Size = UDim2.fromOffset(226, 30)
panel.Position = env.__auto_keeper_spot or UDim2.new(0.5, -113, 0, 38)
panel.BackgroundTransparency = 1
panel.Parent = gui

-- Drag from anywhere on the panel. A finger that moved was a drag, so it does not press the button.
local finger, fingerFrom, panelFrom, dragged

local function grab(input)
	local kind = input.UserInputType
	if not finger and (kind == Enum.UserInputType.Touch or kind == Enum.UserInputType.MouseButton1) then
		finger, fingerFrom, panelFrom, dragged = input, input.Position, panel.Position, false
	end
end

table.insert(connections, UserInputService.InputChanged:Connect(function(input)
	if finger and (input == finger or input.UserInputType == Enum.UserInputType.MouseMovement) then
		local moved = input.Position - fingerFrom
		if dragged or math.abs(moved.X) + math.abs(moved.Y) > 10 then
			dragged = true
			local screen, size = gui.AbsoluteSize, panel.AbsoluteSize
			local x = math.clamp(panelFrom.X.Scale * screen.X + panelFrom.X.Offset + moved.X, 0, math.max(0, screen.X - size.X))
			local y = math.clamp(panelFrom.Y.Scale * screen.Y + panelFrom.Y.Offset + moved.Y, 0, math.max(0, screen.Y - size.Y))
			panel.Position = UDim2.fromOffset(x, y)
			env.__auto_keeper_spot = panel.Position -- kept for the next run
		end
	end
end))
table.insert(connections, UserInputService.InputEnded:Connect(function(input)
	if input == finger or (finger and input.UserInputType == Enum.UserInputType.MouseButton1) then
		finger = nil
	end
end))

local function button(text, x, width, onTap)
	local b = Instance.new("TextButton")
	b.Size, b.Position = UDim2.fromOffset(width, 30), UDim2.fromOffset(x, 0)
	b.BackgroundColor3, b.BackgroundTransparency = Color3.fromRGB(25, 25, 30), 0.25
	b.TextColor3, b.TextSize, b.Font, b.Text = GREEN, 13, Enum.Font.GothamBold, text
	Instance.new("UICorner").Parent = b
	b.Parent = panel
	table.insert(connections, b.InputBegan:Connect(grab))
	table.insert(connections, b.Activated:Connect(function()
		if not dragged then
			onTap()
		end
	end))
	return b
end

main = button("Keeper: starting...", 0, 190, function()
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
button("X", 196, 30, stop)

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
