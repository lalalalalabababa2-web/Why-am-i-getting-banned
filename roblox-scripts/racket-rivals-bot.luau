-- Racket Rivals bot v1 (Roblox place 90906407195271, Luau, executor with VirtualInputManager, touch screen)
-- Plays the match for you: predicts the shuttle, runs to it, charges, swings, aims away from the opponent, serves.
-- It plays through the game's own thumbstick and buttons: no remotes, no hooks.

local Players = game:GetService("Players")
local RunService = game:GetService("RunService")
local UserInputService = game:GetService("UserInputService")
local Input = game:GetService("VirtualInputManager")
local ReplicatedStorage = game:GetService("ReplicatedStorage")
local me = Players.LocalPlayer

local env = getgenv and getgenv() or _G
if env.__racket_bot then
	env.__racket_bot() -- remove an earlier copy
end

local REACH = 12 -- studs from you to the shuttle when the bot lets the swing go (the game allows 14)
local CHARGE = 0.44 -- seconds of holding for a full-power swing (the game needs 0.4)
local SWING_REST = 0.35 -- seconds between swings
local HOME = 40 -- studs behind the net where it waits
local OUT = 3 -- a shuttle landing this far past your back line is left alone
local AIM_SIDE, AIM_DEPTH = 24, 55 -- where it aims: studs off the middle, studs past the net
local STEP = 1 / 60
local STICK, BUTTON, DASH = 7, 8, 9 -- one finger each

local courts = workspace:WaitForChild("Courts", 10)
local buttons = me:WaitForChild("PlayerGui"):WaitForChild("INPUT_BUTTONS", 10)
assert(courts and buttons, "Court not found: run this inside Racket Rivals")
local pad = buttons:WaitForChild("TouchFrame")

local running, enabled = true, true
local connections = {}
local main

local function flat(v)
	return Vector3.new(v.X, 0, v.Z)
end

local function say(text)
	local line = "Bot: " .. text
	if main.Text ~= line then
		main.Text = line
	end
end

------------------------------------------------------------------ fingers

local offset = Vector2.zero -- what to add to a screen position for a touch (the top bar)

local function touch(id, state, at)
	Input:SendTouchEvent(id, state, at.X + offset.X, at.Y + offset.Y)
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
	local ok = pcall(touch, BUTTON, 0, aim)
	task.wait(0.1)
	pcall(touch, BUTTON, 2, aim)
	task.wait(0.1)
	connection:Disconnect()
	if ok and landed then
		offset = aim - landed
		return true
	end
	return false
end

local function center(name)
	local layout = pad:FindFirstChild("LayoutFrame")
	local holder = layout and layout:FindFirstChild(name)
	local object = holder and holder:FindFirstChild("Object")
	return object and object.AbsolutePosition + object.AbsoluteSize / 2
end

-- thumbstick
local stickAt, stuckSince, stickFails = nil, nil, 0

local function releaseStick()
	if stickAt then
		pcall(touch, STICK, 2, stickAt)
		stickAt = nil
	end
	stuckSince = nil
end

local function run(direction, humanoid) -- a flat world direction
	local frame = pad:FindFirstChild("DynamicThumbstickFrame")
	if stickFails >= 3 or not frame then
		humanoid:Move(direction, false) -- the stick does not answer: ask the character directly
		return
	end
	local look = flat(workspace.CurrentCamera.CFrame.LookVector).Unit
	local right = Vector3.new(-look.Z, 0, look.X)
	local view = workspace.CurrentCamera.ViewportSize
	local push = math.min(view.X, view.Y) > 500 and 46 or 24 -- past full speed, short of the dash ring
	local corner, size = frame.AbsolutePosition, frame.AbsoluteSize
	local left = math.max(corner.X, 0)
	local base = Vector2.new(left + (corner.X + size.X - left) * 0.34, corner.Y + size.Y * 0.43)
	local at = base + Vector2.new(direction:Dot(right), -direction:Dot(look)) * push
	if not stickAt then
		touch(STICK, 0, base)
	end
	stickAt = at
	touch(STICK, 1, at)

	if humanoid.MoveDirection.Magnitude > 0.1 then
		stuckSince, stickFails = nil, 0
	else
		stuckSince = stuckSince or os.clock()
		if os.clock() - stuckSince > 0.5 then
			stickFails += 1
			releaseStick() -- put the finger down again
		end
	end
end

local function tap(name, id)
	local at = center(name)
	if at then
		task.spawn(function()
			pcall(touch, id, 0, at)
			task.wait(0.06)
			pcall(touch, id, 2, at)
		end)
	end
end

-- swing button
local heldAt, pressedAt, restUntil = nil, 0, 0

local function press()
	local at = center("Swing_Button")
	if at then
		heldAt, pressedAt = at, os.clock()
		touch(BUTTON, 0, at)
	end
end

local function release()
	if heldAt then
		pcall(touch, BUTTON, 2, heldAt)
		heldAt, restUntil = nil, os.clock() + SWING_REST
	end
end

local function letGo()
	release()
	releaseStick()
end

------------------------------------------------------------------ finding the shuttle

local meshes, names = {}, { Ball = true, Shuttle = true, Shuttlecock = true }
do
	local assets = ReplicatedStorage:FindFirstChild("Assets")
	local balls = assets and assets:FindFirstChild("Balls")
	if balls then
		for _, kind in balls:GetChildren() do
			names[kind.Name] = true
		end
		for _, part in balls:GetDescendants() do
			if part:IsA("MeshPart") and part.MeshId ~= "" then
				meshes[part.MeshId] = true
			end
		end
	end
end

-- The game scrambles the shuttle's position except while a frame is being drawn, so it is only read in RenderStepped.
local shuttles = {} -- part -> { at, time of the last movement }

local function consider(part)
	if not part:IsA("BasePart") or part.Name == "Part" and part.Material == Enum.Material.Neon then
		return -- the white copies are only the smash effect
	elseif names[part.Name] or part:IsA("MeshPart") and meshes[part.MeshId] then
		shuttles[part] = { at = part.Position, moved = 0 }
	end
end

table.insert(connections, workspace.DescendantAdded:Connect(function(part)
	consider(part)
end))
for _, top in workspace:GetChildren() do
	if top.Name ~= "Lobby" and top.Name ~= "QualityTiers" then
		consider(top)
		for _, part in top:GetDescendants() do
			consider(part)
		end
	end
end

local function findShuttle(court, now)
	local best, latest
	for part, seen in shuttles do
		if not part:IsDescendantOf(workspace) then
			shuttles[part] = nil
		else
			local at = part.Position
			if (at - seen.at).Magnitude > 0.02 then
				seen.at, seen.moved = at, now
			end
			local here = math.abs(at.X - court.x) < court.wide / 2 + 30 and math.abs(at.Z - court.net) < court.long + 60
			if here and (not latest or seen.moved > latest) then
				best, latest = part, seen.moved
			end
		end
	end
	return best, latest
end

------------------------------------------------------------------ court and flight

local court

local function readCourt(character, root)
	local id = character:GetAttribute("GameId")
	local model = id and courts:FindFirstChild(tostring(id))
	local map = model and model:FindFirstChild("Map")
	local colliders = map and map:FindFirstChild("Colliders")
	local net = colliders and colliders:FindFirstChild("Net")
	local floors = map and map:FindFirstChild("TeamKillParts")
	if not (net and floors) then
		return nil
	end
	local side = root.Position.Z > net.Position.Z and 1 or -1
	if court and court.id == id and court.side == side then
		return court
	end
	for _, floor in floors:GetChildren() do
		if (floor.Position.Z - net.Position.Z) * side > 0 then -- your half
			return {
				id = id,
				side = side, -- your half is net + side * depth
				net = net.Position.Z,
				x = floor.Position.X,
				wide = floor.Size.X,
				long = math.abs(floor.Position.Z - net.Position.Z) + floor.Size.Z / 2,
				ground = floor.Position.Y + floor.Size.Y / 2 + 1,
			}
		end
	end
	return nil
end

-- The game's own flight rule: sideways speed eases toward 12 studs/s, falling eases toward 16, both at rate 2.56.
local rules = ReplicatedStorage:FindFirstChild("RoundSettings")
rules = rules and rules:FindFirstChild("Configuration")
local function rule(name, usual)
	local value = rules and rules:GetAttribute(name)
	return typeof(value) == "number" and value or usual
end
local CRUISE, FALL, DRAG = rule("BallDeflectSpeed", 12), rule("BallTerminalVelocity", 16), rule("BallDragFactor", 2.56)

local function push(v, dt)
	local speed = v.Magnitude
	local wanted = speed > 1e-3 and CRUISE / speed or 0
	return v + Vector3.new(v.X * wanted - v.X, -FALL - v.Y, v.Z * wanted - v.Z) * (DRAG * dt)
end

local function flight(at, v, ground) -- path[i] is the place after i steps
	local path = {}
	for i = 1, 360 do
		v = push(v, STEP)
		at += v * STEP
		path[i] = at
		if at.Y <= ground then
			break
		end
	end
	return path
end

-- Speed from the last few positions; starts over when the shuttle is hit.
local samples, tracked = {}, nil

local function speedOf(part, now)
	local at = part.Position
	if part ~= tracked then
		tracked, samples = part, {}
	end
	local last = samples[#samples]
	if last and (at - last.at).Magnitude < 1e-4 then
		if now - last.t > 0.15 then
			samples = { last }
		end
	else
		if last and #samples >= 2 then
			local before = samples[#samples - 1]
			local old = (last.at - before.at) / (last.t - before.t)
			local new = (at - last.at) / math.max(now - last.t, 1e-3)
			if (new - old).Magnitude > 25 + old.Magnitude * 0.5 then
				samples = { last }
			end
		end
		table.insert(samples, { at = at, t = now })
		while #samples > 5 do
			table.remove(samples, 1)
		end
	end
	if #samples < 3 then
		return nil
	end
	local first, final = samples[1], samples[#samples]
	local span = final.t - first.t
	if span < 0.02 then
		return nil
	end
	return push((final.at - first.at) / span, span / 2) -- the average is half the span old
end

------------------------------------------------------------------ playing

local carry = { normal = 95, full = 125 } -- how far each swing flies, in studs; corrected after every hit
local aimX, turnActive, shot, dashReady, jumpReady = 0, false, nil, 0, 0
local servedAt, quietSince = 0, 0

-- Everyone else on your court: their team number and place.
local function others(character)
	local id, out = character:GetAttribute("GameId"), {}
	for _, list in { Players:GetPlayers(), workspace:FindFirstChild("Bots") and workspace.Bots:GetChildren() or {} } do
		for _, other in list do
			local body = if other:IsA("Player") then other.Character else other
			if body and body ~= character and body:IsA("Model") and body:GetAttribute("GameId") == id then
				local root = body:FindFirstChild("HumanoidRootPart")
				if root then
					table.insert(out, { team = body:GetAttribute("Team"), at = root.Position })
				end
			end
		end
	end
	return out
end

local function pickAim(character, people) -- the corner with the most room
	local team, best, most = character:GetAttribute("Team"), nil, -1
	for _, x in math.random() < 0.5 and { AIM_SIDE, -AIM_SIDE } or { -AIM_SIDE, AIM_SIDE } do
		local corner, space = Vector3.new(court.x + x, 0, court.net - court.side * AIM_DEPTH), 200
		for _, p in people do
			if p.team ~= team then
				space = math.min(space, (flat(p.at) - corner).Magnitude)
			end
		end
		if space > most + 3 then
			best, most = corner.X, space
		end
	end
	aimX = best
end

local function wantsPower(depth)
	local plain, full = carry.normal - depth, carry.full - depth -- where each would land past the net
	return full < court.long - 8 or plain < 12
end

local function goTo(spot, root, humanoid, near)
	local way = flat(spot - root.Position)
	if way.Magnitude > near then
		run(way.Unit, humanoid)
		return true
	end
	releaseStick()
	return false
end

local function isServing()
	local layout = pad:FindFirstChild("LayoutFrame")
	local button = layout and layout:FindFirstChild("Swing_Button")
	-- no title on touch screens in some versions; standing on the serve spot with no shuttle around also counts
	local title = button and button:FindFirstChild("TitleLabel", true)
	return title ~= nil and string.lower(title.Text) == "serve"
end

-- The first place on the path you can get to. Returns place, seconds until then, and whether it needs a jump.
local function meet(path, root, speed)
	local stand = court.ground + 3
	local jump
	for i = 3, #path do
		local p, t = path[i], i * STEP
		local depth = (p.Z - court.net) * court.side
		if depth > 1 and depth < court.long + 14 then
			local height = math.abs(p.Y - stand)
			local gap = flat(p - root.Position).Magnitude
			if height < REACH - 3 then
				local arm = math.sqrt((REACH - 2) ^ 2 - height ^ 2)
				if math.max(0, gap - arm) / speed + 0.05 <= t then
					return p, t, false
				end
			elseif not jump and p.Y > stand and height < REACH + 8 and math.max(0, gap - 5) / speed + 0.25 <= t then
				jump = { p, t }
			end
		end
	end
	if jump then
		return jump[1], jump[2], true
	end
	return nil
end

local function play(now)
	local character = me.Character
	local root = character and character:FindFirstChild("HumanoidRootPart")
	local humanoid = character and character:FindFirstChildOfClass("Humanoid")
	if not (root and humanoid and me:GetAttribute("IsInGame")) then
		court = nil
		letGo()
		say("waiting for a match")
		return
	end
	court = readCourt(character, root)
	if not court then
		letGo()
		say("waiting for a match")
		return
	end

	local people, mate = others(character), nil
	for _, p in people do
		if p.team == character:GetAttribute("Team") then
			if not mate or (p.at - root.Position).Magnitude < (mate - root.Position).Magnitude then
				mate = p.at
			end
		end
	end
	local home = Vector3.new(court.x, 0, court.net + court.side * HOME)
	if mate then -- doubles: each takes a side
		home += Vector3.new((root.Position.X > mate.X and 1 or -1) * court.wide * 0.22, 0, 0)
	end

	local depth = (root.Position.Z - court.net) * court.side
	local part, moved = findShuttle(court, now)
	local live = part and now - moved < 0.4
	if live then
		quietSince = now
	end

	-- serve
	if isServing() or depth > court.long - 8 and now - quietSince > 1.2 then
		releaseStick()
		turnActive = false
		if heldAt then
			if now - pressedAt > 0.08 then
				release()
				servedAt = now
			end
		elseif now - servedAt > 1.5 then
			if servedAt < now - 8 then
				pickAim(character, people)
				servedAt = now - 0.7 -- look where it aims first
			else
				press()
			end
		end
		say("serving")
		return
	end

	local v = live and speedOf(part, now)
	if not live then
		turnActive = false
		letGo()
		say(part and "ready" or "looking for the shuttle")
		return
	elseif not v then
		return
	end

	local path = flight(part.Position, v, court.ground)
	local land = path[#path]
	local landDepth = (land.Z - court.net) * court.side
	local coming = v.Z * court.side > 0 and landDepth > 0 or landDepth > 0 and (part.Position.Z - court.net) * court.side > 0

	-- learn from the last swing where that swing really goes
	if shot and v.Z * court.side < 0 then
		local flew = math.abs(land.Z - shot.z)
		if now - shot.t > 0.1 then
			carry[shot.kind] += (math.clamp(flew, 50, 170) - carry[shot.kind]) * 0.4
			shot = nil
		end
	elseif shot and now - shot.t > 0.6 then
		shot = nil
	end

	if not coming then
		turnActive = false
		release()
		goTo(home, root, humanoid, 3)
		say("back to position")
		return
	end
	if not turnActive then
		turnActive = true
		pickAim(character, people)
	end

	local out = landDepth > court.long + OUT or math.abs(land.X - court.x) > court.wide / 2 + OUT
	if out then
		releaseStick()
		if heldAt and now - pressedAt > 1 then
			release()
		end
		say("leaving it, going out")
		return
	end

	-- get there
	local speed = math.max(humanoid.WalkSpeed, 12)
	local spot, when, needsJump = meet(path, root, speed)
	local goal = flat(spot or land)
	if mate and (flat(mate) - goal).Magnitude + 4 < (flat(root.Position) - goal).Magnitude then
		if heldAt and now - pressedAt > 0.6 then
			release()
		end
		goTo(home, root, humanoid, 3)
		say("teammate's ball")
		return
	end
	if spot then
		goTo(spot + Vector3.new(0, 0, court.side * 3), root, humanoid, 2)
		if needsJump and now > jumpReady and when < 0.45 and flat(spot - root.Position).Magnitude < 9 then
			jumpReady = now + 1
			tap("Jump_Button", DASH)
		end
		say("going for it")
	else
		local moving = goTo(land, root, humanoid, 2)
		if moving and now > dashReady and humanoid.MoveDirection.Magnitude > 0.5 and flat(land - root.Position).Magnitude > 13 then
			dashReady = now + 1
			tap("Dash_Button", DASH)
		end
		say("chasing it")
	end

	-- swing
	local gap = (part.Position - root.Position).Magnitude
	local power = wantsPower(depth)
	if not heldAt then
		if now < restUntil then
			return
		end
		local arrives = gap < REACH and 0 or nil
		if not arrives then
			for i = 1, math.min(#path, 45) do
				if (path[i] - root.Position).Magnitude < REACH then
					arrives = i * STEP
					break
				end
			end
		end
		arrives = arrives or when
		if arrives and arrives < (power and CHARGE + 0.03 or 0.1) then
			press()
		end
	elseif gap <= REACH then
		local held = now - pressedAt
		local stays = 0 -- how much longer it remains in reach
		for i = 1, math.min(#path, 40) do
			if (path[i] - root.Position).Magnitude > REACH or path[i].Y < court.ground + 1.5 then
				break
			end
			stays = i * STEP
		end
		local patience = (power and CHARGE or 0.05) - held
		if patience <= 0 or stays < patience + 0.07 then
			release()
			shot = { t = now, z = part.Position.Z, kind = held >= 0.4 and "full" or "normal" }
			say("swing!")
		end
	elseif now - pressedAt > 2 then
		release()
	end
end

-- Turns the view (and with it the shot) toward the chosen corner, keeping your zoom and tilt.
local function turnView(dt)
	local character = me.Character
	local root = character and character:FindFirstChild("HumanoidRootPart")
	if not (running and enabled and court and root) then
		return
	end
	local camera = workspace.CurrentCamera
	local look = camera.CFrame.LookVector
	local target = Vector3.new(aimX ~= 0 and aimX or court.x, 0, court.net - court.side * AIM_DEPTH) - flat(root.Position)
	local turn = math.atan2(-target.X, -target.Z) - math.atan2(-look.X, -look.Z)
	turn = (turn + math.pi) % (2 * math.pi) - math.pi
	if math.abs(turn) > 0.01 then
		turn = math.clamp(turn, -4 * dt, 4 * dt)
		local pivot = CFrame.new(root.Position)
		camera.CFrame = pivot * CFrame.Angles(0, turn, 0) * pivot:Inverse() * camera.CFrame
	end
end

------------------------------------------------------------------ on/off button

local gui = Instance.new("ScreenGui")
gui.Name = "HelperRacket"
gui.ResetOnSpawn = false
gui.DisplayOrder = 50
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

main = button("Bot: starting...", -111, 188, function()
	enabled = not enabled
	main.TextColor3 = enabled and GREEN or GRAY
	if not enabled then
		letGo()
		say("off")
	end
end)

local VIEW = "RacketBotView"
local function stop()
	running = false
	letGo()
	pcall(function()
		RunService:UnbindFromRenderStep(VIEW)
	end)
	for _, c in connections do
		c:Disconnect()
	end
	gui:Destroy()
	env.__racket_bot = nil
end
env.__racket_bot = stop
button("X", 81, 30, stop)

------------------------------------------------------------------ loop

if not calibrate() then
	say("touches don't work here")
	return
end
if not running then
	return
end

RunService:BindToRenderStep(VIEW, Enum.RenderPriority.Last.Value, turnView)

local complained = false
table.insert(connections, RunService.RenderStepped:Connect(function()
	if not (running and enabled) then
		return
	end
	local ok, problem = pcall(play, os.clock())
	if not ok then
		letGo()
		if not complained then
			complained = true
			warn("[racket bot] " .. tostring(problem))
		end
		say("error, see console")
	end
end))
