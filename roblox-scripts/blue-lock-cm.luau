-- Blue Lock Rivals CM bot v1 (Roblox place 18668065416, Luau, executor with VirtualInputManager, touch screen)
-- Plays centre midfield: gets open and asks for the ball, passes, dribbles past pressure, shoots into the corners,
-- and without the ball it presses, slides and covers the middle. Works for any outfield position.
-- Run it in a match. Tap the panel to switch it on and off, drag it anywhere.
-- It walks your character, turns the camera to aim and taps the game's own buttons: no remotes, no hooks.

local Players = game:GetService("Players")
local RunService = game:GetService("RunService")
local UserInputService = game:GetService("UserInputService")
local Input = game:GetService("VirtualInputManager")
local me = Players.LocalPlayer

local env = getgenv and getgenv() or _G
if env.__auto_cm then
	env.__auto_cm() -- remove an earlier copy
end

-- From the game's own ball code
local SHOT_START, SHOT_CHARGE, SHOT_FULL = 50, 125, 110 -- shot power, how fast it grows a second, and the most
local SHOT_LIFT, SHOT_LOWEST = 0.3, -0.05 -- added to where the camera looks; looking further down does nothing
local SLIDE_SPEED, SLIDE_SLOWS, SLIDE_REST = 65, 60, 3.1
local DRIBBLE_REST = 3.1
local MOVE_COST = 10 -- stamina a slide or a dribble needs
local GRAVITY = workspace.Gravity
local LIFT = 1.3666667 * 60 -- the game holds the ball up between heights 8 and 27
local FLOOR = 8.9 -- height of the ball's middle on the grass
-- Choices
local GOAL_HALF, GOAL_TOP = 19, 21 -- studs: aim inside the posts (22.5) and the crossbar (26)
local SHOOT_FROM = 135 -- studs to the goal
local DANGER = 12 -- studs: an opponent this close makes you get rid of the ball
local KEEPER = 30 -- studs a second a keeper covers once he reacts
local PASS_WAIT = 0.35 -- seconds from deciding to the ball leaving
local STEP = 1 / 60
local FINGER = 9

local goals = workspace:WaitForChild("Goals", 10)
local areas = workspace:WaitForChild("PenaltyArea", 10)
local mobile = me:WaitForChild("PlayerGui"):WaitForChild("Mobile", 10)
assert(goals and areas and mobile, "Pitch not found: run this inside Blue Lock Rivals")

local running, enabled = true, true
local connections = {}
local main

local function say(text)
	local line = "CM: " .. text
	if main.Text ~= line then
		main.Text = line
	end
end

local function flat(v)
	return Vector3.new(v.X, 0, v.Z)
end

local function value(root, name)
	local item = root and root:FindFirstChild(name)
	return item and item.Value
end

------------------------------------------------------------------ pressing the game's buttons

local offset = Vector2.zero -- what to add to a screen position for a touch (the top bar)
local useMouse = false

local function finger(state, at) -- 0 is down, 2 is up
	if useMouse then
		Input:SendMouseButtonEvent(at.X + offset.X, at.Y + offset.Y, 0, state == 0, game, 1)
	else
		Input:SendTouchEvent(FINGER, state, at.X + offset.X, at.Y + offset.Y)
	end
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
	local ok = pcall(finger, 0, aim)
	task.wait(0.1)
	pcall(finger, 2, aim)
	task.wait(0.1)
	connection:Disconnect()
	if ok and landed then
		offset = aim - landed
		return true
	end
	return false
end

local function buttonAt(name)
	for _, side in { "Ball", "NoBall" } do
		local frame = mobile:FindFirstChild(side)
		local item = frame and frame.Visible and frame:FindFirstChild(name)
		if item and item.Visible then
			return item.AbsolutePosition + item.AbsoluteSize / 2
		end
	end
	return nil
end

local pressing = false -- there is one finger

local function press(name, seconds)
	local at = not pressing and buttonAt(name)
	if not at then
		return false
	end
	pressing = true
	pcall(finger, 0, at)
	task.wait(seconds or 0.03)
	pcall(finger, 2, at)
	pressing = false
	return true
end

------------------------------------------------------------------ the pitch and everyone on it

local pitch -- mine, theirs (goal lines), way (1 or -1: where you attack), mid (Z of the middle), half (half the width)

local function readPitch()
	local team = me.Team and me.Team.Name
	local area = team and areas:FindFirstChild(team)
	if not area then
		return nil
	end
	local lines = {}
	for _, goal in goals:GetChildren() do
		local line = goal:FindFirstChild("GoalLine")
		if line then
			table.insert(lines, line.Position)
		end
	end
	if #lines < 2 then
		return nil
	end
	table.sort(lines, function(a, b)
		return (a - area.Position).Magnitude < (b - area.Position).Magnitude
	end)
	local play = workspace:FindFirstChild("PlayArea")
	local wide = play and play:IsA("BasePart") and math.min(play.Size.X, play.Size.Z) / 2 - 8 or 100
	return {
		mine = flat(lines[1]), theirs = flat(lines[2]),
		way = lines[2].X > lines[1].X and 1 or -1,
		mid = (lines[1].Z + lines[2].Z) / 2,
		half = math.clamp(wide, 70, 130),
	}
end

local function inside(spot, edge)
	local low, high = math.min(pitch.mine.X, pitch.theirs.X) + edge, math.max(pitch.mine.X, pitch.theirs.X) - edge
	return Vector3.new(math.clamp(spot.X, low, high), 0, math.clamp(spot.Z, pitch.mid - pitch.half + edge, pitch.mid + pitch.half - edge))
end

local mates, foes, holder = {}, {}, nil -- everyone else, and whoever has the ball

local function look()
	mates, foes, holder = {}, {}, nil
	local function add(body, friend)
		local root = body and body:FindFirstChild("HumanoidRootPart")
		local values = body and body:FindFirstChild("Values")
		if not (root and values) or root.Position.Y > 60 then
			return
		end
		local humanoid = body:FindFirstChildOfClass("Humanoid")
		local one = {
			body = body, root = root, values = values, friend = friend,
			at = flat(root.Position), move = flat(root.AssemblyLinearVelocity),
			speed = math.clamp(humanoid and humanoid.WalkSpeed or 25, 20, 45),
			goalie = value(values, "Goalie") == true,
		}
		table.insert(friend and mates or foes, one)
		if value(values, "HasBall") == true then
			holder = one
		end
	end
	local keepers = {}
	for _, player in Players:GetPlayers() do
		local side = player.Team and player.Team.Name
		if player ~= me and (side == "Home" or side == "Away") then
			add(player.Character, player.Team == me.Team)
			keepers[side] = keepers[side] or value(player.Character and player.Character:FindFirstChild("Values"), "Goalie") == true
		end
	end
	local bots = workspace:FindFirstChild("AI")
	for _, side in bots and bots:GetChildren() or {} do
		if not keepers[side.Name] then -- the game's own keeper only plays when nobody took the spot
			add(side:FindFirstChild("GK"), side.Name == me.Team.Name)
		end
	end
end

local function nearest(list, spot, skipGoalie)
	local best, far = nil, math.huge
	for _, one in list do
		local d = (one.at - spot).Magnitude
		if d < far and not (skipGoalie and one.goalie) then
			best, far = one, d
		end
	end
	return best, far
end

-- How free the way is from a to b for a ball that covers it in `seconds`: studs to spare, below 0 when somebody gets to it
-- `wait` is how long until the ball leaves.
local function lane(a, b, seconds, wait)
	local spare = 40
	for _, foe in foes do
		for part = 0.05, 1, 0.19 do
			local t = part * seconds
			local d = (foe.at + foe.move * math.min(t + wait, 0.5) - a:Lerp(b, part)).Magnitude
			spare = math.min(spare, d - 4 - 18 * math.max(0, t - 0.3))
		end
	end
	return spare
end

------------------------------------------------------------------ the ball

-- path[i] is the ball after i steps. Stops early where stopAt (an X) is passed, going the way `going`.
local function predict(p, v, count, stopAt, going)
	local path, low = {}, 0
	for i = 1, count do
		local vx, vy, vz = v.X, v.Y - GRAVITY * STEP, v.Z
		if p.Y <= 18 then
			low += 1
			local keep = math.max(0, 0.999 - low / 3000)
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
		if stopAt and (p.X - stopAt) * going >= 0 then
			return path, true
		end
	end
	return path, false
end

-- when and where somebody can first touch the ball
local function meets(path, at, speed)
	for i, p in path do
		if p.Y < 15.5 and (flat(p) - at).Magnitude - 3 <= speed * i * STEP then
			return i * STEP, p
		end
	end
	local last = path[#path]
	return math.max(#path * STEP, (flat(last) - at).Magnitude / speed), last
end

------------------------------------------------------------------ what to do with the ball

local kick = env.__auto_cm_kick or 1 -- ball speed for each point of shot power; measured again on every shot
local kickKnown = env.__auto_cm_kick ~= nil

-- The best shot from here: where to look, how long to charge, and by how much it beats the keeper
local function bestShot(root)
	local from = root.Position
	local far = (pitch.theirs - flat(from)).Magnitude
	if far > SHOOT_FROM or (pitch.theirs.X - from.X) * pitch.way < 6 then
		return nil
	end
	local keeper
	for _, foe in foes do
		if foe.goalie and (not keeper or (foe.at - pitch.theirs).Magnitude < (keeper.at - pitch.theirs).Magnitude) then
			keeper = foe
		end
	end
	local best
	local ball = Vector3.new(from.X, 9.5, from.Z)
	for side = -GOAL_HALF, GOAL_HALF, GOAL_HALF / 3 do
		local target = pitch.theirs + Vector3.new(0, 0, side)
		local way = (target - flat(from)).Unit
		for _, up in { SHOT_LOWEST, 0.06, 0.16 } do
			local aim = Vector3.new(way.X * math.sqrt(1 - up * up), up, way.Z * math.sqrt(1 - up * up))
			local fits, seconds, height = true, 0, 0
			for _, strong in kickKnown and { 1 } or { 1, 1.5 } do
				local path, there = predict(ball, (aim + Vector3.new(0, SHOT_LIFT, 0)) * (SHOT_FULL * kick * strong), 130, pitch.theirs.X, pitch.way)
				local last = path[#path]
				if not there or last.Y > GOAL_TOP then
					fits = false
					break
				end
				seconds, height = math.max(seconds, #path * STEP), math.max(height, last.Y)
			end
			if fits then
				local beats = 30
				if keeper then
					-- a keeper reacts late, then runs and dives
					local reach = 5 + KEEPER * math.max(0, seconds - 0.3) * math.clamp(1 - (keeper.at - pitch.theirs).Magnitude / 200, 0.3, 1)
					local there = pitch.theirs + (flat(from) - pitch.theirs).Unit * math.min((keeper.at - pitch.theirs).Magnitude, far)
					local line = flat(from):Lerp(target, math.clamp(1 - (there - pitch.theirs).Magnitude / far, 0, 1))
					beats = math.min(30, (keeper.at - line).Magnitude - reach)
				end
				local clear = 40
				for _, foe in foes do
					if not foe.goalie then
						local along = (foe.at - flat(from)):Dot(way)
						if along > 1 and along < far then
							clear = math.min(clear, (foe.at - flat(from) - way * along).Magnitude - 3.5)
						end
					end
				end
				local score = beats + math.min(clear, 6) * 2 + height * 0.15 - far * 0.08
				if clear > -0.5 and (not best or score > best.score) then
					best = { target = target, up = up, score = score, far = far, beats = beats }
				end
			end
		end
	end
	return best
end

local function bestPass(root, hurry)
	local from = flat(root.Position)
	local best
	for _, mate in mates do
		local goal = mate.at + mate.move -- the game leads its passes by one second
		local far = (goal - from).Magnitude
		if far > 14 and far < 170 and not (mate.goalie and not hurry) and value(mate.values, "InCutscene") ~= true then
			local seconds = 0.25 + far / math.clamp(far * 1.5, 30, 120)
			local free = lane(from + flat(root.AssemblyLinearVelocity) * PASS_WAIT, goal, seconds, PASS_WAIT)
			local _, room = nearest(foes, goal)
			local ahead = (goal.X - from.X) * pitch.way
			local score = ahead * 0.45 + math.min(room, 35) * 0.8 + math.clamp(free, -20, 14) * 1.6 - math.abs(far - 55) * 0.15
			if (pitch.theirs - goal).Magnitude < 110 then
				score += 15 -- they can shoot from there
			end
			if mate.goalie then
				score -= 40
			end
			if (inside(goal, 0) - goal).Magnitude > 3 then -- they are about to run out of play
				score -= 40
			end
			if free > (hurry and -4 or 1) and (not best or score > best.score) then
				best = { mate = mate, score = score, ahead = ahead, free = free, room = room }
			end
		end
	end
	return best
end

------------------------------------------------------------------ actions that take a moment

local wish = nil -- the direction to walk this frame
local aim = nil -- function: where the camera has to look
local busy = false
local slideAt, dribbleAt, askAt = -10, -10, -10
local count = { passes = 0, shots = 0, tackles = 0 }

local function body()
	local character = me.Character
	local root = character and character:FindFirstChild("HumanoidRootPart")
	local humanoid = character and character:FindFirstChildOfClass("Humanoid")
	local values = character and character:FindFirstChild("Values")
	if root and humanoid and values then
		return root, humanoid, values, character
	end
	return nil
end

local function hasBall()
	local _, _, values = body()
	return values ~= nil and value(values, "HasBall") == true
end

local function stamina()
	local stats = me:FindFirstChild("PlayerStats")
	return value(stats, "Stamina") or 100
end

-- runs one action at a time; the walking and the camera keep going meanwhile
local function start(action)
	if busy then
		return
	end
	busy = true
	task.spawn(function()
		local ok, problem = pcall(action)
		if not ok then
			warn("[cm bot] " .. tostring(problem))
		end
		busy, aim = false, nil
	end)
end

local function waitFor(seconds, done)
	local till = os.clock() + seconds
	while running and enabled and os.clock() < till do
		if done() then
			return true
		end
		task.wait()
	end
	return false
end

local function shoot(plan)
	start(function()
		say("shooting")
		aim = function(root)
			local way = (plan.target - flat(root.Position)).Unit
			local level = math.sqrt(1 - plan.up * plan.up)
			return Vector3.new(way.X * level, plan.up, way.Z * level)
		end
		press("Shoot", (SHOT_FULL - SHOT_START) / SHOT_CHARGE + 0.04)
		-- the ball flies where you look when the server answers, so keep aiming until it is gone
		local ball
		if waitFor(1, function()
			ball = workspace:FindFirstChild("Football")
			return not hasBall() and ball ~= nil and ball.AssemblyLinearVelocity.Magnitude > 40
		end) then
			count.shots += 1
			local speed = flat(ball.AssemblyLinearVelocity).Magnitude / math.sqrt(1 - plan.up * plan.up) / SHOT_FULL
			if speed > 0.5 and speed < 4 then
				kick = kickKnown and kick * 0.5 + speed * 0.5 or speed
				kickKnown, env.__auto_cm_kick = true, kick
			end
			task.wait(0.05)
		end
	end)
end

local function pass(plan)
	start(function()
		say("passing")
		local mate = plan.mate
		aim = function(root)
			local goal = flat(mate.root.Position) + flat(mate.root.AssemblyLinearVelocity) * 0.3
			local way = (goal - flat(root.Position)).Unit
			return Vector3.new(way.X, -0.12, way.Z).Unit
		end
		task.wait(0.12) -- the game picks who gets it from where you look
		press("Pass")
		if waitFor(0.9, function()
			return not hasBall()
		end) then
			count.passes += 1
			task.wait(0.1)
		end
	end)
end

local function dribble()
	dribbleAt = os.clock()
	start(function()
		say("dribbling past")
		press("Dribble")
		task.wait(0.15)
	end)
end

local function slide(foe)
	slideAt = os.clock()
	start(function()
		say("sliding in")
		aim = function(root)
			local goal = flat(foe.root.Position) + flat(foe.root.AssemblyLinearVelocity) * 0.15
			local way = (goal - flat(root.Position)).Unit
			return Vector3.new(way.X, -0.2, way.Z).Unit
		end
		task.wait(0.05)
		press("Slide")
		if waitFor(0.6, hasBall) then
			count.tackles += 1
		end
	end)
end

local function ask()
	askAt = os.clock()
	task.spawn(press, "Request")
end

-- Run is a switch and its state only shows in your speed. So remember the speeds seen with and without the ball:
-- clearly nearer the slow one means walking. A tap that changed nothing is not repeated for a while.
local run = { fast = {}, slow = {}, at = -10, rest = 1.5, tired = false }
local hurry = false -- this frame's job is worth the stamina

local function keepRunning(humanoid, has, now)
	local left = stamina()
	run.tired = left < 18 or (run.tired and left < 45)
	local speed = humanoid.WalkSpeed
	if speed < 12 then
		return -- stunned or held
	end
	if run.tapped and now - run.at > 0.4 then
		run.rest = math.abs(speed - run.tapped) > 0.5 and 0.8 or math.min(run.rest * 2, 12)
		run.tapped = nil
	end
	run.fast[has] = math.max(run.fast[has] or speed, speed)
	run.slow[has] = math.min(run.slow[has] or speed, speed)
	local fast, slow = run.fast[has], run.slow[has]
	local known = fast - slow > 1
	local sprinting = known and speed > (fast + slow) / 2
	if hurry and left > (sprinting and 4 or 16) then
		run.needed = now
	end
	local want = not run.tired or now - (run.needed or 0) < 3
	if run.tapped or pressing or busy or now - run.at < run.rest then
		return
	end
	if not known or want ~= sprinting then
		run.at, run.tapped = now, speed
		task.spawn(press, "Run")
	end
end

------------------------------------------------------------------ playing

local function walk(root, spot, near)
	local way = flat(spot) - flat(root.Position)
	if way.Magnitude > near then
		wish = way.Unit
	end
end

local gotAt, thinkAt = 0, 0
local shotPlan, passPlan = nil, nil
local carryWay = nil

local function withBall(root, now)
	if gotAt == 0 then
		gotAt, thinkAt, carryWay = now, 0, nil
	end
	local at = flat(root.Position)
	local foe, far = nearest(foes, at)
	local closing = foe and far > 0.1 and (foe.move - flat(root.AssemblyLinearVelocity)):Dot((at - foe.at).Unit) or 0
	local contact = closing > 1 and (far - 5) / closing or 9
	local danger = far < DANGER or contact < 0.5
	hurry = far < 30
	local toGoal = (pitch.theirs - at).Magnitude

	if now - thinkAt > 0.1 then
		thinkAt = now
		shotPlan, passPlan = bestShot(root), bestPass(root, danger)
	end
	-- carry it: the best of 16 directions, toward their goal and away from people
	local best, bestWay = -math.huge, nil
	local goalWay = (pitch.theirs - at).Unit
	for i = 0, 15 do
		local angle = i * math.pi / 8
		local way = Vector3.new(math.cos(angle), 0, math.sin(angle))
		local score = way:Dot(goalWay) * 14
		local there = at + way * 14
		score -= (there - inside(there, 7)).Magnitude * 6
		for _, one in foes do
			local d = (one.at + one.move * 0.35 - there).Magnitude
			score -= math.max(0, 26 - d) * (one.goalie and 0.3 or 0.9)
		end
		if carryWay then
			score += way:Dot(carryWay) * 3 -- no zigzag
		end
		if score > best then
			best, bestWay = score, way
		end
	end
	carryWay = bestWay
	wish = bestWay
	if busy or now - gotAt < 0.12 then
		return
	end

	local held = now - gotAt
	local openShot = shotPlan and shotPlan.beats > (toGoal < 70 and 0 or 4)
	local goodPass = passPlan and passPlan.score > 12
	if openShot and not (goodPass and toGoal > 100 and passPlan.ahead > 40) then
		shoot(shotPlan)
	elseif danger and far < 12 and now - dribbleAt > DRIBBLE_REST and stamina() > MOVE_COST + 2 then
		dribble()
	elseif danger and passPlan then
		pass(passPlan)
	elseif shotPlan and (toGoal < 60 or (danger and toGoal < 110)) then
		shoot(shotPlan)
	elseif goodPass and ((passPlan.ahead > 25 and held > 0.3) or (passPlan.score > 28 and held > 0.8) or held > 3) then
		pass(passPlan)
	else
		say(string.format("on the ball | %d passes %d shots", count.passes, count.shots))
	end
end

local spot, spotAt = nil, 0

-- a teammate has it: find a free place to get it
local function support(root, from, now)
	local at = flat(root.Position)
	local function worth(there)
		local _, room = nearest(foes, there)
		local _, crowd = nearest(mates, there, true)
		local far = (there - from).Magnitude
		return math.clamp(lane(from, there, 0.25 + far / 75, 0), -20, 12) * 1.5
			+ math.min(room, 30)
			+ math.min(crowd, 30) * 0.7
			+ (there.X - from.X) * pitch.way * 0.12
			- math.abs(there.Z - pitch.mid) * 0.1 -- a midfielder stays central
			- (there - at).Magnitude * 0.22
	end
	if now - spotAt > 0.3 or not spot then
		spotAt = now
		local best = spot and worth(spot) + 4 or -math.huge
		for forward = -40, 60, 20 do
			for side = -60, 60, 20 do
				local there = inside(from + Vector3.new(forward * pitch.way, 0, side), 14)
				-- the strikers run into the box, you stay where a pass back or a long shot is on
				if (there - from).Magnitude > 18 and (pitch.theirs.X - there.X) * pitch.way > 45 then
					local score = worth(there)
					if score > best then
						best, spot = score, there
					end
				end
			end
		end
	end
	spot = spot or inside(from, 14)
	walk(root, spot, 3)
	local _, room = nearest(foes, at)
	local far = (from - at).Magnitude
	if now - askAt > 4 and not busy and not pressing and room > 12 and far < 120 and lane(from, at, 0.25 + far / 75, 0) > 4 then
		ask()
	end
	say(string.format("getting open | %d passes", count.passes))
end

-- between the ball and your goal, leaning toward the most dangerous free opponent
local function cover(root, from)
	local home = pitch.mine - from
	local there = from + home.Unit * math.clamp(home.Magnitude * 0.35, math.min(18, home.Magnitude * 0.5), 75)
	local threat, most = nil, 0
	for _, foe in foes do
		if not foe.goalie and foe ~= holder then
			local _, marked = nearest(mates, foe.at, true)
			local danger = math.min(marked, 40) + 120 - (foe.at - pitch.mine).Magnitude * 0.5
			if danger > most then
				threat, most = foe, danger
			end
		end
	end
	if threat then
		local block = threat.at:Lerp(from, 0.25)
		there = there:Lerp(block, 0.35)
	end
	walk(root, inside(there, 8), 3)
	say(string.format("covering | %d tackles", count.tackles))
end

local function defend(root, foe, now)
	local at = flat(root.Position)
	local far = (foe.at - at).Magnitude
	if foe.goalie then
		cover(root, foe.at)
		return
	end
	local _, others = nearest(mates, foe.at, true)
	if not (far < others + 6 or far < 28) then
		cover(root, foe.at)
		return
	end
	-- run to where they will be, on the side of your own goal
	local lead = math.clamp(far / 45, 0, 0.9)
	local home = (pitch.mine - foe.at).Unit
	walk(root, foe.at + foe.move * lead + home * math.min(4, far * 0.3), 0.5)
	hurry = far < 40
	say("pressing")
	if busy or now - slideAt < SLIDE_REST or stamina() <= MOVE_COST + 2 or value(foe.values, "Dribbling") == true then
		return
	end
	-- does a slide get there? it starts fast and dies out
	for t = 0.06, 0.34, 0.04 do
		local reach = SLIDE_SPEED * t - SLIDE_SLOWS / 2 * t * t
		local there = (foe.at + foe.move * (t + 0.12) - at).Magnitude
		if math.abs(there - reach) < 3 and far < 17 then
			slide(foe)
			return
		end
	end
end

local function loose(root, humanoid, ball, now)
	local at = flat(root.Position)
	local path = predict(ball.Position, ball.AssemblyLinearVelocity, 110)
	local speed = math.max(humanoid.WalkSpeed, 20)
	local mine, where = meets(path, at, speed)
	local ours, theirs = math.huge, math.huge
	for _, mate in mates do
		if not mate.goalie then
			ours = math.min(ours, (meets(path, mate.at, mate.speed)))
		end
	end
	for _, foe in foes do
		theirs = math.min(theirs, (meets(path, foe.at, foe.speed)))
	end
	if mine <= ours + 0.2 or (mine < 0.7 and mine < theirs) then
		walk(root, where, 0.5)
		hurry = math.abs(mine - theirs) < 1
		say("to the ball")
		-- jump for a high ball, never while holding it: the game flicks it away then
		local soon = path[10]
		if soon and soon.Y > 15 and soon.Y < 21 and (flat(soon) - at - flat(root.AssemblyLinearVelocity) * 0.15).Magnitude < 4 then
			humanoid.Jump = true
		end
	elseif ours <= theirs then
		support(root, flat(where), now)
	else
		cover(root, flat(where))
	end
end

local function play(now)
	wish, hurry = nil, false
	local root, humanoid, values, character = body()
	local team = me.Team and me.Team.Name
	if not root or (team ~= "Home" and team ~= "Away") then
		pitch = nil
		say("waiting for a match")
		return
	end
	if value(values, "InCutscene") == true then
		say("cutscene")
		return
	end
	if value(values, "Goalie") == true then
		say("you are the GK, use the keeper")
		return
	end
	if value(character, "IsRagdoll") == true then
		say("knocked over")
		return
	end
	if not pitch or pitch.team ~= team then
		pitch = readPitch()
		if not pitch then
			say("no pitch here")
			return
		end
		pitch.team, spot = team, nil
	end
	look()
	local has = value(values, "HasBall") == true
	if has then
		withBall(root, now)
	else
		gotAt = 0
		local ball = workspace:FindFirstChild("Football")
		if holder then
			if holder.friend then
				support(root, holder.at, now)
			else
				defend(root, holder, now)
			end
		elseif ball and ball:IsA("BasePart") and ball.Position.Y < 200 then
			loose(root, humanoid, ball, now)
		else
			walk(root, pitch.mine:Lerp(pitch.theirs, 0.42), 4)
			say("ready")
		end
	end
	if wish then
		keepRunning(humanoid, has, now)
	end
end

------------------------------------------------------------------ on/off button

local gui = Instance.new("ScreenGui")
gui.Name = "HelperMidfield"
gui.ResetOnSpawn = false
gui.Parent = gethui and gethui() or game:GetService("CoreGui")

local GREEN, GRAY = Color3.fromRGB(110, 230, 130), Color3.fromRGB(150, 150, 150)
local panel = Instance.new("Frame")
panel.Size = UDim2.fromOffset(246, 30)
panel.Position = env.__auto_cm_spot or UDim2.new(0.5, -123, 0, 38)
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
			env.__auto_cm_spot = panel.Position -- kept for the next run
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

main = button("CM: starting...", 0, 210, function()
	enabled = not enabled
	main.TextColor3 = enabled and GREEN or GRAY
	say(enabled and "on" or "off")
end)

local WALK = "AutoMidfield"
local function stop()
	running = false
	pcall(function()
		RunService:UnbindFromRenderStep(WALK)
	end)
	for _, c in connections do
		c:Disconnect()
	end
	gui:Destroy()
	env.__auto_cm = nil
end
env.__auto_cm = stop
button("X", 216, 30, stop)

------------------------------------------------------------------ loop

useMouse = not calibrate()
if not running then
	return
end

local complained = false
-- after the game's own controls and camera, so these win while the bot needs them
RunService:BindToRenderStep(WALK, Enum.RenderPriority.Last.Value, function()
	if not (running and enabled) then
		return
	end
	local ok, problem = pcall(play, os.clock())
	if not ok then
		wish = nil
		if not complained then
			complained = true
			warn("[cm bot] " .. tostring(problem))
		end
		say("error, see console")
	end
	local root, humanoid = body()
	if not root then
		return
	end
	if aim then
		local way = aim(root)
		if way.X == way.X then -- not when standing exactly on the target
			local camera = workspace.CurrentCamera
			local middle = root.Position + Vector3.new(0, 2, 0)
			local away = math.clamp((camera.CFrame.Position - middle).Magnitude, 6, 25)
			local from = middle - way * away
			from = Vector3.new(from.X, math.max(from.Y, 9), from.Z)
			camera.CFrame = CFrame.lookAt(from, from + way)
			wish = wish or flat(way).Unit
		end
	end
	if wish then
		humanoid:Move(wish, false)
	end
end)
