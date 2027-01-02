-- Steal & Defend Pets bot v3.0 (Roblox place 96713292621821, Luau, any executor, touch screen)
-- Plays by itself: buys the best wild pet you can afford, puts it on a stand, collects cash and locks the base.
-- Defend: chases whoever takes your pet and hits them with your bat. Steal: hacks a base's laser door and brings
-- its best pet home, walking around traps and
-- jumping to dodge cannons, traps and bats. Rebirth: rebirths when it pays off, and buys the land, bat and upgrades it asks for.
-- Sell: sells bag pets that are worse than everything on your stands.
-- Build: places Pet Stands from your bag, rolls for defenses and traps, buys the affordable ones and places them.
-- Jump: hops all the time in other bases, on the way home with a pet and while chasing.
-- Steal from: tap to choose one player, or Auto. It buys the Speed Coil and runs with it: the speed the game allows.
-- It walks, holds the game's own prompts and taps the screen: no remotes, no hooks. It never outbids players and
-- never presses a Robux button. Drag the panel anywhere; - shrinks it to one button, X twice closes it.

local Players = game:GetService("Players")
local RunService = game:GetService("RunService")
local UserInputService = game:GetService("UserInputService")
local PathfindingService = game:GetService("PathfindingService")
local ReplicatedStorage = game:GetService("ReplicatedStorage")
local GuiService = game:GetService("GuiService")
local me = Players.LocalPlayer
local playerGui = me:WaitForChild("PlayerGui")

local env = getgenv and getgenv() or _G
if env.__pet_bot then
	env.__pet_bot() -- remove an earlier copy
end

local ISLAND, ISLAND_SIZE = Vector3.new(0, 0, 2000), 52 -- where wild pets walk around
local PAYBACK = 1500 -- seconds: skip a pet that takes longer than this to earn its price
local BETTER = 1.2 -- a replacement must earn at least this many times what it replaces
local MUTATION = { Golden = 1.5, Peppermint = 1.75, Diamond = 2, Galaxy = 2.5, Rainbow = 3, Admin = 3 }

local ROUND = 40 -- seconds between walks around your own cash pads
local FINGER = 7 -- touch id for the bot's taps, away from your real fingers
-- price, cash multiplier and what else each rebirth asks for
local REBIRTH = {
	{ 5e3, 1.5 },
	{ 1e5, 2, Tiles = 2, Bat = "Stone Bat" },
	{ 1.5e6, 2.5, Upgrades = 11, Defenses = 6 },
	{ 1.5e7, 3, Pets = 20, Builds = 15 },
	{ 1e8, 3.5, Tiles = 11, Bat = "Diamond Bat" },
	{ 4e8, 4, Upgrades = 21, Defenses = 8 },
	{ 1.5e9, 5, Pets = 30, Builds = 26 },
	{ 4e9, 6, Tiles = 18, Bat = "Void Bat" },
	{ 1e10, 7, Upgrades = 27, Defenses = 11 },
	{ 2.5e10, 8, Pets = 36, Builds = 34 },
	{ 7.5e10, 10, Tiles = 22, Bat = "Demon Bat" },
}

local on = env.__pet_bot_on or { Defend = true, Steal = true, Rebirth = true, Sell = true }
if on.Build == nil then
	on.Build = true
end
if on.Jump == nil then
	on.Jump = true
end
env.__pet_bot_on = on

local wild = workspace:WaitForChild("WildPets", 10)
local plots = workspace:WaitForChild("Map"):WaitForChild("Plots", 10)
local shared = ReplicatedStorage:WaitForChild("Shared", 10)
local petList = shared and shared:WaitForChild("Assets"):WaitForChild("Pets", 10)
local data = me:WaitForChild("PlayerData", 10)
local moneyValue = data and data:WaitForChild("Stats"):WaitForChild("Money", 10)
assert(wild and plots and petList and moneyValue, "Run this inside Steal & Defend Pets")

local running, enabled = true, true
local connections = {}

------------------------------------------------------------------ panel

local gui = Instance.new("ScreenGui")
gui.Name = "HelperPetBot"
gui.ResetOnSpawn = false
gui.Parent = gethui and gethui() or game:GetService("CoreGui")

local GREEN, GRAY = Color3.fromRGB(110, 230, 130), Color3.fromRGB(150, 150, 150)
local panel = Instance.new("Frame")
local WIDE, TALL = 286, 86
panel.Size = UDim2.fromOffset(WIDE, TALL)
panel.Position = env.__pet_bot_spot or UDim2.new(0.5, -143, 0, 60)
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
			env.__pet_bot_spot = panel.Position
		end
	end
end))
table.insert(connections, UserInputService.InputEnded:Connect(function(input)
	if input == finger or (finger and input.UserInputType == Enum.UserInputType.MouseButton1) then
		finger = nil
	end
end))

local function button(text, x, width, onTap, y, height)
	local b = Instance.new("TextButton")
	b.Size, b.Position = UDim2.fromOffset(width, height or 30), UDim2.fromOffset(x, y or 0)
	b.BackgroundColor3, b.BackgroundTransparency = Color3.fromRGB(25, 25, 30), 0.25
	b.TextColor3, b.TextSize, b.Font, b.Text = GREEN, 13, Enum.Font.GothamBold, text
	b.TextTruncate = Enum.TextTruncate.AtEnd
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

local main, fold
local function say(text)
	local line = "Bot: " .. text
	if main.Text ~= line then
		main.Text = line
	end
end

local log = env.__pet_bot_log or {} -- what the bot found out, for debugging; kept when the script runs again
env.__pet_bot_log = log

local function note(text)
	if #log >= 200 then
		table.remove(log, 1)
	end
	table.insert(log, string.format("%.1f %s", os.clock(), text))
end

------------------------------------------------------------------ what things are worth

local base = {} -- pet name -> dollars a second
for _, folder in petList:GetChildren() do
	local rate = folder:FindFirstChild("MPS")
	base[folder.Name] = rate and rate.Value or 0
end

local function worth(name, mutation)
	return (base[name] or 0) * (MUTATION[mutation] or 1)
end

local function short(n)
	for _, step in { { 1e9, "B" }, { 1e6, "M" }, { 1e3, "K" } } do
		if n >= step[1] then
			return string.format("$%.1f%s", n / step[1], step[2])
		end
	end
	return string.format("$%d", n)
end

local function myPlot()
	local name = me:GetAttribute("Plot")
	return name and plots:FindFirstChild(name)
end

local function myStands()
	local plot, list = myPlot(), {}
	local builds = plot and plot:FindFirstChild("Builds")
	for _, stand in builds and builds:GetChildren() or {} do
		local pad = stand.Name == "Pet Stand" and stand:FindFirstChild("MoneyPad", true)
		if pad then
			local pet = stand:GetAttribute("Pet")
			table.insert(list, {
				model = stand,
				pad = pad,
				pet = pet,
				worth = pet and worth(pet, stand:GetAttribute("PetMutation")) or 0,
			})
		end
	end
	return list
end

-- cash waiting on a stand
local function pot(stand)
	local model = stand.model
	local rate, since = model:GetAttribute("PetRate"), model:GetAttribute("PetPotAt")
	if not (stand.pet and rate and since) then
		return 0
	end
	return (model:GetAttribute("PetPot") or 0) + rate * math.max(0, workspace:GetServerTimeNow() - since)
end

local function myTools()
	local list = {}
	for _, place in { me:FindFirstChild("Backpack"), me.Character } do
		for _, tool in place:GetChildren() do
			local pet = tool:IsA("Tool") and tool:GetAttribute("Pet")
			if pet then
				table.insert(list, { tool = tool, worth = worth(pet, tool:GetAttribute("Mutation")), count = tool:GetAttribute("Count") or 1 })
			end
		end
	end
	table.sort(list, function(a, b)
		return a.worth > b.worth
	end)
	return list
end

-- what the stands will earn once everything in the bag and everything walking home is placed, worst first
local function slots(stands, tools)
	local list, walking = {}, 0
	for _, stand in stands do
		table.insert(list, stand.worth)
	end
	table.sort(list)
	local function add(value)
		if list[1] and value > list[1] * 1.01 then
			list[1] = value
			table.sort(list)
		end
	end
	for _, t in tools do
		for _ = 1, math.min(t.count, #list) do
			add(t.worth)
		end
	end
	for _, marker in wild:GetChildren() do
		if marker:GetAttribute("OwnerUserId") == me.UserId then
			walking += 1
			add(worth(marker:GetAttribute("Pet"), marker:GetAttribute("Mutation")))
		end
	end
	return list, walking
end

------------------------------------------------------------------ walking

local wish, follow = nil, nil -- a direction to walk, or a function giving a place to stay close to

local function flat(v)
	return Vector3.new(v.X, 0, v.Z)
end

local function body()
	local character = me.Character
	local root = character and character:FindFirstChild("HumanoidRootPart")
	local humanoid = character and character:FindFirstChildOfClass("Humanoid")
	if root and humanoid and humanoid.Health > 0 then
		return root, humanoid, character
	end
	return nil
end

local sight = RaycastParams.new()
sight.FilterType = Enum.RaycastFilterType.Exclude

-- true when you can walk straight there: nothing in the way and solid ground all along
local function clearWay(from, to, character)
	local way = flat(to - from)
	if way.Magnitude > 60 then
		return false
	end
	sight.FilterDescendantsInstances = { character, workspace:FindFirstChild("WildPetModels"), wild }
	local ahead = way.Magnitude > 0.1 and way.Unit or Vector3.new(1, 0, 0)
	local side = Vector3.new(-ahead.Z, 0, ahead.X)
	for _, height in { -2.3, -1.5, -0.7, -0.2, 0.3, 1 } do -- low railings, thin shop counters
		for _, edge in { -0.9, 0.9 } do
			local hit = workspace:Raycast(from + Vector3.new(0, height, 0) + side * edge, way, sight)
			if hit and hit.Instance.CanCollide then
				return false
			end
		end
	end
	local steps = math.ceil(way.Magnitude / 3)
	for i = 1, steps do
		local ground = workspace:Raycast(from + way * (i / steps), Vector3.new(0, -6, 0), sight)
		if not ground or ground.Instance.Name == "Water" or not ground.Instance.CanCollide then
			return false
		end
	end
	return true
end

local function findPath(from, to)
	for _, jump in { false, true } do -- jumping paths run along fence tops, so they are the last resort
		local try = PathfindingService:CreatePath({ AgentRadius = 2, AgentHeight = 5, AgentCanJump = jump })
		local ok = pcall(function()
			try:ComputeAsync(from, to)
		end)
		if ok and try.Status == Enum.PathStatus.Success then
			return try:GetWaypoints()
		end
	end
	return nil
end

local alarm, defending = nil, false -- alarm: someone to chase

local function gearNamed(pattern)
	for _, place in { me.Character, me:FindFirstChild("Backpack") } do
		for _, tool in place:GetChildren() do
			if tool:IsA("Tool") and string.find(tool:GetAttribute("GearName") or "", pattern) then
				return tool
			end
		end
	end
	return nil
end

-- holds the Speed Coil on long walks and swaps it for the bat, or nothing, near the end
local rush = false -- inside somebody's base: keep the coil in hand

local function coil(humanoid, character, far)
	if rush then
		far = 99
	end
	local held = character:FindFirstChildOfClass("Tool")
	local gear = held and held:GetAttribute("GearName") or ""
	if far > (defending and 11 or 30) and not me:GetAttribute("StealName") then
		local tool = gear ~= "Speed Coil" and (not held or string.find(gear, "Bat$")) and gearNamed("^Speed Coil$")
		if tool then
			humanoid:EquipTool(tool)
		end
	elseif far < (defending and 8 or 13) and gear == "Speed Coil" then
		local bat = defending and gearNamed("Bat$")
		if bat then
			humanoid:EquipTool(bat)
		else
			humanoid:UnequipTools()
		end
	end
end

-- a jump over a railing ends in the water, so look where it would land
local function dryAhead(from, way, reach)
	for far = 3, reach or 12, 3 do
		local ground = workspace:Raycast(from + way * far + Vector3.new(0, 3, 0), Vector3.new(0, -12, 0), sight)
		if not ground or ground.Instance.Name == "Water" then
			return false
		end
	end
	return true
end

-- somebody close enough to hit you
local function hunted(root)
	for _, player in Players:GetPlayers() do
		local other = player ~= me and player.Character and player.Character:FindFirstChild("HumanoidRootPart")
		if other and (other.Position - root.Position).Magnitude < 11 then
			return true
		end
	end
	return false
end

-- a way off whatever the bot is stuck on: the clearest of eight directions
local function wayOut(from, toward, character)
	local best, bestScore
	for i = 0, 7 do
		local way = Vector3.new(math.cos(i * math.pi / 4), 0, math.sin(i * math.pi / 4))
		if clearWay(from, from + way * 6, character) then
			local score = way:Dot(toward) + math.random() * 1.5
			if not best or score > bestScore then
				best, bestScore = way, score
			end
		end
	end
	return best
end

local trail = {} -- where the bot walked lately, to back out of corners

-- Walks to where() until it is `near` studs away. Gives up when told to, when stuck, or out of time.
local function goTo(where, near, seconds, wanted)
	local started = os.clock()
	local path, step, aimed, pathAt, misses = nil, 1, nil, -10, 0
	local markAt, markTime, stuck = nil, 0, 0
	local straight, straightAt = false, -1
	while running and enabled and os.clock() - started < seconds do
		local root, humanoid, character = body()
		local target = where()
		if not (root and target) or (wanted and not wanted()) then
			break
		end
		if alarm and not defending and not me:GetAttribute("StealName") then
			break
		end
		local now, here = os.clock(), root.Position
		if flat(target - here).Magnitude <= near then
			wish = nil
			return true
		end

		if not markAt or flat(here - markAt).Magnitude > 2 then
			markAt, markTime = here, now
			table.insert(trail, here)
			if #trail > 15 then
				table.remove(trail, 1)
			end
		elseif now - markTime > 0.9 then
			stuck += 1
			markTime, path = now, nil
			if stuck > 6 then
				note(string.format("stuck at %d, %d, %d while: %s", here.X, here.Y, here.Z, main.Text))
				break
			end
			local out
			if stuck % 3 == 1 then -- first back the way it came
				for i = #trail, 1, -1 do
					local back = flat(trail[i] - here)
					if back.Magnitude > 6 then
						out = back.Magnitude < 25 and back.Unit or nil
						break
					end
				end
			elseif stuck % 3 == 2 then
				out = wayOut(here, flat(target - here).Unit, character)
			end
			if out then
				wish = out
				task.wait(0.5)
				continue
			end
			if dryAhead(here, flat(target - here).Unit) then
				humanoid.Jump = true
			end
		end
		coil(humanoid, character, flat(target - here).Magnitude)
		local carrying = me:GetAttribute("StealName") ~= nil
		local gap = flat(target - here).Magnitude
		-- a bat or a bite goes below you; stay down for the last steps and wherever a jump could end in the water
		if wish and ((carrying and (on.Jump or hunted(root))) or (on.Jump and defending and gap > 16)) and gap > 8
			and dryAhead(here, wish, humanoid.WalkSpeed * 0.6) then
			humanoid.Jump = true
		end

		if now - straightAt > 0.2 then
			straight, straightAt = clearWay(here, target, character), now
		end
		if stuck % 2 == 0 and straight then
			wish, path = flat(target - here).Unit, nil
		else
			if (not path or flat(target - aimed).Magnitude > 7) and now - pathAt > 0.4 then
				pathAt = now
				local found = findPath(here, target)
				if found then
					path, step, aimed, misses = found, 2, target, 0
				else
					misses += 1
					if misses > 4 then
						break
					end
				end
				root = body()
				if not root then
					break
				end
				here = root.Position
			end
			local point = path and path[step]
			while point and flat(point.Position - here).Magnitude < 2.2 do
				step += 1
				point = path[step]
			end
			if point then
				if point.Action == Enum.PathWaypointAction.Jump and flat(point.Position - here).Magnitude < 5 then
					humanoid.Jump = true
				end
				wish = flat(point.Position - here).Unit
			else
				wish, path = nil, nil -- never walk blind: the bases are surrounded by water
			end
		end
		task.wait(0.05)
	end
	wish = nil
	return false
end

------------------------------------------------------------------ screen taps

local input
pcall(function()
	input = game:GetService("VirtualInputManager")
end)
local offset = GuiService:GetGuiInset()
-- three ways to tap; executors differ in which ones reach the game
local WAYS = {
	touch = function(x, y)
		input:SendTouchEvent(FINGER, 0, x, y)
		task.wait(0.04)
		input:SendTouchEvent(FINGER, 2, x, y)
	end,
	mouse = function(x, y)
		input:SendMouseButtonEvent(x, y, 0, true, game, 1)
		task.wait(0.04)
		input:SendMouseButtonEvent(x, y, 0, false, game, 1)
	end,
	key = function(code)
		input:SendKeyEvent(true, code, false, game)
		task.wait(0.04)
		input:SendKeyEvent(false, code, false, game)
	end,
}

local way, keys = nil, false -- the tap that works here, and whether key presses work

local function tapAt(x, y)
	local ok, problem = pcall(WAYS[way], x, y)
	if not ok then
		note(way .. " failed: " .. tostring(problem))
	end
	return ok
end

-- finds a tap that reaches the game and how far it lands from where buttons say they are
local checked = false
local function calibrate()
	if checked then
		return
	end
	checked = true
	local aim = workspace.CurrentCamera.ViewportSize * Vector2.new(0.68, 0.3)
	local landed, pressed
	local connection = UserInputService.InputBegan:Connect(function(item)
		local kind = item.UserInputType
		if item.KeyCode == Enum.KeyCode.Home then
			pressed = true
		elseif kind == Enum.UserInputType.Touch or kind == Enum.UserInputType.MouseButton1 then
			local at = Vector2.new(item.Position.X, item.Position.Y)
			if math.abs(at.X - aim.X) < 70 and math.abs(at.Y - aim.Y) < 90 then -- camera notch and top bar
				landed = at
			end
		end
	end)
	for _, name in { "touch", "mouse" } do
		way = name
		tapAt(aim.X, aim.Y)
		task.wait(0.2)
		note(name .. (landed and string.format(" works, shifted %d, %d", aim.X - landed.X, aim.Y - landed.Y) or " does not arrive"))
		if landed then
			offset = aim - landed
			break
		end
		way = nil
	end
	local ok, problem = pcall(WAYS.key, Enum.KeyCode.Home)
	task.wait(0.2)
	keys = pressed == true
	note("key " .. (keys and "works" or "does not arrive " .. (ok and "" or tostring(problem))))
	connection:Disconnect()
end

local function press(item)
	local spot, size = item.AbsolutePosition, item.AbsoluteSize
	if size.X < 4 or size.Y < 4 then
		return false
	end
	calibrate()
	if not way then
		if firesignal then
			note("pressing " .. item.Name .. " directly")
			return pcall(firesignal, item.Activated)
		end
		return false
	end
	local p, ps = panel.AbsolutePosition, panel.AbsoluteSize
	local at = spot + size / 2
	if at.X > p.X and at.X < p.X + ps.X and at.Y > p.Y and at.Y < p.Y + ps.Y then
		panel.Visible = false -- the panel is covering it
		task.delay(0.4, function()
			panel.Visible = true
		end)
		task.wait(0.05)
	end
	return tapAt(at.X + offset.X, at.Y + offset.Y)
end

local function child(root, ...)
	for _, name in { ... } do
		root = root and root:FindFirstChild(name)
	end
	return root
end

local function kids(root, name)
	local folder = root:FindFirstChild(name)
	return folder and folder:GetChildren() or {}
end

local function cash(text)
	local n, unit = string.match(text or "", "^%$([%d%.,]+)(%a*)$")
	n = n and tonumber((string.gsub(n, ",", "")))
	local scale = ({ [""] = 1, k = 1e3, m = 1e6, b = 1e9, t = 1e12 })[string.lower(unit or "")]
	return n and scale and n * scale or nil
end

------------------------------------------------------------------ prompts

local function promptNear(name, spot, reach)
	local holder = workspace.Terrain:FindFirstChild(name)
	local prompt = holder and holder:FindFirstChildWhichIsA("ProximityPrompt")
	if prompt and prompt.Enabled and flat(holder.WorldPosition - spot).Magnitude <= reach then
		return prompt
	end
	return nil
end

-- holds a prompt like a finger would, and lets go early when ok() says it changed
local function hold(prompt, try, ok)
	if ok and not ok() then
		return
	end
	if try > 2 and fireproximityprompt then
		fireproximityprompt(prompt) -- the plain way did not work twice
		return
	end
	prompt:InputHoldBegin()
	local till = os.clock() + prompt.HoldDuration + 0.12
	while os.clock() < till and not (ok and not ok()) do
		task.wait()
	end
	prompt:InputHoldEnd()
end

local function waitFor(seconds, done)
	local till = os.clock() + seconds
	while running and os.clock() < till do
		if done() then
			return true
		end
		task.wait(0.05)
	end
	return false
end

------------------------------------------------------------------ jobs

local avoid = setmetatable({}, { __mode = "k" }) -- things that failed, left alone for a while

local function skipped(thing)
	return (avoid[thing] or 0) > os.clock()
end

local function place(tool, stand)
	local root, humanoid = body()
	if not root then
		return
	end
	say("placing " .. tostring(tool:GetAttribute("Pet")))
	local pad = stand.pad
	local before = stand.model:GetAttribute("PetId")
	local done = false
	if goTo(function()
		return pad.Parent and pad.Position
	end, 1.5, 40) then
		root, humanoid = body()
		if root and tool.Parent then
			humanoid:EquipTool(tool)
			for try = 1, 4 do
				local prompt
				waitFor(1, function()
					prompt = promptNear("PetStandPrompt", stand.model:GetPivot().Position, 9)
					return prompt ~= nil
				end)
				if prompt and tool.Parent == me.Character then
					hold(prompt, try)
				end
				done = waitFor(1, function()
					return stand.model:GetAttribute("PetId") ~= before
				end)
				if done then
					break
				end
			end
		end
	end
	root, humanoid = body()
	if root then
		humanoid:UnequipTools()
	end
	if not done then
		avoid[stand.model] = os.clock() + 20
	end
end

local lastRound = -100

local function collect(least)
	lastRound = os.clock()
	local visited = {}
	while running and enabled and not alarm do
		local root = body()
		local best, bestFar
		for _, stand in root and myStands() or {} do
			if not visited[stand.model] and pot(stand) >= least then
				local far = (stand.pad.Position - root.Position).Magnitude
				if not best or far < bestFar then
					best, bestFar = stand, far
				end
			end
		end
		if not best then
			return
		end
		visited[best.model] = true
		say("collecting " .. short(pot(best)))
		local since = best.model:GetAttribute("PetPotAt")
		if goTo(function()
			return best.pad.Parent and best.pad.Position
		end, 1, 40) then
			waitFor(0.7, function()
				return best.model:GetAttribute("PetPotAt") ~= since
			end)
		end
	end
end

local function lockBase()
	local plot = myPlot()
	local now = workspace:GetServerTimeNow()
	if not plot or plot:GetAttribute("LockHeld") or (plot:GetAttribute("LockedUntil") or 0) > now
		or (plot:GetAttribute("LockCooldownUntil") or 0) > now then
		return
	end
	local locks = plot:FindFirstChild("Locks")
	local pad = locks and locks:FindFirstChild("BaseLock")
	if pad and not skipped(pad) then
		say("locking the base")
		goTo(function()
			return pad:GetPivot().Position
		end, 1.5, 25)
		if not waitFor(1, function()
			return (plot:GetAttribute("LockedUntil") or 0) > workspace:GetServerTimeNow()
		end) then
			avoid[pad] = os.clock() + 60
		end
	end
end

-- a pet nobody owns yet, that you can pay for right now
local function free(marker)
	local only = marker:GetAttribute("OnlyFor")
	return marker.Parent == wild and marker:GetAttribute("OwnerUserId") == nil and marker:GetAttribute("Gone") == nil
		and (marker:GetAttribute("Bids") or 0) == 0 and (only == nil or only == me.UserId)
		and (marker:GetAttribute("Price") or math.huge) <= moneyValue.Value
end

local function bestBuy(root, humanoid, lowest)
	local best, bestGain
	local now = workspace:GetServerTimeNow()
	for _, marker in wild:GetChildren() do
		if free(marker) and not skipped(marker) then
			local value = worth(marker:GetAttribute("Pet"), marker:GetAttribute("Mutation"))
			local gain = value - lowest
			local arrive = flat(marker.Position - root.Position).Magnitude / math.max(humanoid.WalkSpeed, 1) * 1.25 + 1
			local left = (marker:GetAttribute("ExpiresAt") or math.huge) - now
			if value > lowest * BETTER and marker:GetAttribute("Price") / gain < PAYBACK and arrive < left
				and (not best or gain > bestGain) then
				best, bestGain = marker, gain
			end
		end
	end
	return best
end

-- rebirths 4, 7 and 10 ask for different pets and builds, so remember which ones you had
local found = env.__pet_bot_found or {}
env.__pet_bot_found = found
local seek = {} -- Pets / Builds: true while the next rebirth still needs new ones
local CHEAP = 0.05 -- share of your cash a new kind may cost

local function newPet(root, humanoid)
	local now = workspace:GetServerTimeNow()
	for _, marker in seek.Pets and wild:GetChildren() or {} do
		local arrive = flat(marker.Position - root.Position).Magnitude / math.max(humanoid.WalkSpeed, 1) * 1.25 + 1
		if free(marker) and not skipped(marker) and not found[marker:GetAttribute("Pet")]
			and marker:GetAttribute("Price") <= moneyValue.Value * CHEAP
			and arrive < (marker:GetAttribute("ExpiresAt") or math.huge) - now then
			return marker
		end
	end
	return nil
end

-- true when the buy prompt could flip to a pet that is taken or too expensive
local function crowded(marker)
	local root = body()
	if not root then
		return true
	end
	local mine = flat(marker.Position - root.Position).Magnitude
	for _, other in wild:GetChildren() do
		if other ~= marker and not free(other) and flat(other.Position - root.Position).Magnitude < mine + 2.5 then
			return true
		end
	end
	return false
end

local function buy(marker)
	local name = tostring(marker:GetAttribute("Pet"))
	say("buying " .. name .. " " .. short(marker:GetAttribute("Price")))
	local function spot()
		return marker.Parent and marker.Position
	end
	if goTo(spot, 5, 25, function()
		return free(marker)
	end) then
		follow = spot
		for try = 1, 4 do
			local prompt
			waitFor(0.8, function()
				prompt = promptNear("WildPetPrompt", marker.Position, 4)
				return prompt ~= nil or not free(marker)
			end)
			-- without enough cash the game offers Robux instead, so check the money right before pressing
			if not (prompt and free(marker) and prompt.ActionText ~= "Outbid") then
				break
			end
			-- with two pets close together the prompt can jump to the other one: then let go
			hold(prompt, try, function()
				local seen = cash(prompt.ObjectText)
				return prompt.Enabled and prompt.ActionText ~= "Outbid" and free(marker) and not crowded(marker)
					and flat(prompt.Parent.WorldPosition - marker.Position).Magnitude < 3
					and (not seen or seen <= moneyValue.Value)
			end)
			if waitFor(1, function()
				return marker.Parent == nil or marker:GetAttribute("OwnerUserId") ~= nil
			end) then
				if marker:GetAttribute("OwnerUserId") == me.UserId then
					found[name] = true
				end
				break
			end
		end
		follow = nil
	end
	avoid[marker] = os.clock() + 4
end

------------------------------------------------------------------ defend

local function holdGear(pattern)
	local root, humanoid, character = body()
	if not root then
		return nil
	end
	for _, place in { character, me:FindFirstChild("Backpack") } do
		for _, tool in place:GetChildren() do
			local gear = tool:IsA("Tool") and tool:GetAttribute("GearName")
			if gear and string.find(gear, pattern) then
				if tool.Parent ~= character then
					humanoid:EquipTool(tool)
				end
				return tool
			end
		end
	end
	return nil
end

-- the character of a player, or of one of the game's own computer players
local function bodyOf(id)
	local player = Players:GetPlayerByUserId(id)
	local model = player and player.Character
	if not model then
		for _, plot in plots:GetChildren() do
			if plot:GetAttribute("OwnerUserId") == id then
				model = workspace:FindFirstChild(plot:GetAttribute("OwnerName") or "")
			end
		end
	end
	local root = model and model:FindFirstChild("HumanoidRootPart")
	local humanoid = model and model:FindFirstChildOfClass("Humanoid")
	return root and humanoid and humanoid.Health > 0 and root or nil
end

local friends = {}
local function isFriend(player)
	if friends[player] == nil then
		friends[player] = false
		task.spawn(function()
			local ok, yes = pcall(function()
				return me:IsFriendsWith(player.UserId)
			end)
			friends[player] = ok and yes
		end)
	end
	return friends[player]
end

-- first whoever carries your pet, then anyone standing inside your base
local function findThief()
	local root = body()
	local plot = myPlot()
	if not (root and plot and on.Defend) or me:GetAttribute("TutorialStep") then
		return nil
	end
	for _, stand in myStands() do
		local id = stand.model:GetAttribute("StolenBy")
		local thief = id and bodyOf(id)
		if thief and flat(thief.Position - root.Position).Magnitude < 260 then
			return { root = thief, stand = stand.model, id = id }
		end
	end
	local origin = plot:GetAttribute("GridOrigin")
	if origin and flat(origin.Position - root.Position).Magnitude < 90 then
		for _, player in Players:GetPlayers() do
			local other = player ~= me and bodyOf(player.UserId)
			if other and flat(other.Position - origin.Position).Magnitude < 34 and not isFriend(player) then
				return { root = other }
			end
		end
	end
	return nil
end

local function stillThere(thief)
	if not thief.root.Parent then
		return false
	end
	if thief.stand then
		return thief.stand:GetAttribute("StolenBy") ~= nil
	end
	local plot = myPlot()
	local origin = plot and plot:GetAttribute("GridOrigin")
	return origin ~= nil and flat(thief.root.Position - origin.Position).Magnitude < 42
end

local restUntil = 0

local nextSwing = 0
local revenge = {} -- owner id -> until when Auto prefers to steal from them

-- the bat hits what is about five studs in front, a moment after the swing: so swing while still running at them
local function swing(thief)
	local root, _, character = body()
	local held = character and character:FindFirstChildOfClass("Tool")
	if held and os.clock() > nextSwing and string.find(held:GetAttribute("GearName") or "", "Bat$") and thief.root.Parent
		and (thief.root.Position - root.Position).Magnitude < 6.5 then
		nextSwing = os.clock() + 1.05
		held:Activate()
	end
end

local function chase(thief)
	defending = true
	say(thief.stand and "chasing the thief" or "kicking out a visitor")
	local till = os.clock() + (thief.stand and 30 or 12)
	local function spot()
		return thief.root.Parent and thief.root.Position
	end
	local function wanted()
		return stillThere(thief)
	end
	while running and enabled and on.Defend and os.clock() < till and wanted() do
		holdGear("Bat$")
		-- run to where they will be, not where they are
		local arrived = goTo(function()
			local root = body()
			local at = spot()
			if not (root and at) then
				return nil
			end
			swing(thief)
			local lead = math.min(flat(at - root.Position).Magnitude / 30, 1)
			return at + flat(thief.root.AssemblyLinearVelocity) * lead
		end, 3.5, till - os.clock(), wanted)
		if not arrived then
			break
		end
		local bat = holdGear("Bat$")
		if not bat then
			break
		end
		follow = spot
		waitFor(1.05, function()
			swing(thief)
			return not wanted()
		end)
		follow = nil
	end
	follow = nil
	defending = false
	if thief.stand and wanted() and thief.id then
		note("thief got away")
		revenge[thief.id] = os.clock() + 900
	end
	if wanted() then
		restUntil = os.clock() + 15 -- could not catch them: get on with the game for a while
	end
	local root, humanoid = body()
	if root then
		humanoid:UnequipTools()
	end
end

------------------------------------------------------------------ steal

local fails = {} -- plot name -> { times, not before }

local function locked(plot, now)
	return plot:GetAttribute("LockHeld") or (plot:GetAttribute("LockedUntil") or 0) > now
end

local function doorOpen(door, now)
	local laser = door:FindFirstChild("LaserBlock", true)
	return not laser or not laser.CanCollide or (door:GetAttribute("HackedUntil") or 0) > now
end

local function holdable()
	for _, place in { me:FindFirstChild("Backpack"), me.Character } do
		for _, tool in place:GetChildren() do
			if string.find(tool:GetAttribute("GearName") or "", "^Hacking") then
				return true
			end
		end
	end
	return false
end

local GUARDS = 9 -- Auto leaves bases alone that have more cannons, dogs and traps than this

-- the base you picked with the "Steal from" button, or nil for Auto
local function chosen()
	local id = env.__pet_bot_target
	for _, plot in id and plots:GetChildren() or {} do
		if plot:GetAttribute("OwnerUserId") == id then
			return plot
		end
	end
	return nil
end

local function guardsOf(plot)
	return (plot:GetAttribute("BuiltDefenses") or 0) + (plot:GetAttribute("BuiltTraps") or 0)
end

local function bestSteal(lowest)
	local only = chosen()
	local now = workspace:GetServerTimeNow()
	local best, bestScore
	for _, plot in plots:GetChildren() do
		local owner = plot:GetAttribute("OwnerUserId")
		local failed = fails[plot.Name]
		local player = owner and Players:GetPlayerByUserId(owner)
		-- cannons, dogs and traps throw you out, so a well defended base is worth less
		local guards = guardsOf(plot)
		local ease = 1 / (1 + guards * 0.35)
		if (revenge[owner or 0] or 0) > os.clock() then
			ease *= 4
		end
		local wanted = plot == only or (not only and guards <= GUARDS and not (player and isFriend(player)))
		-- brand new players are protected by the game
		local new = player and (player:GetAttribute("Rebirths") or 0) == 0 and (plot:GetAttribute("Income") or 0) <= 100
		if owner and owner ~= me.UserId and wanted and not new and not locked(plot, now)
			and not (failed and failed.till > os.clock()) then
			for _, stand in kids(plot, "Builds") do
				local pet = stand.Name == "Pet Stand" and stand:GetAttribute("Pet")
				if pet and not stand:GetAttribute("StolenBy") and not skipped(stand) and (stand:GetAttribute("PetPlacedAt") or 0) < now then
					local value = worth(pet, stand:GetAttribute("PetMutation"))
					local score = value * ease / (1 + (failed and failed.times or 0))
					if value > lowest * (only and 1.01 or BETTER) and (not best or score > bestScore) then
						best, bestScore = { plot = plot, stand = stand, value = value, name = pet, lowest = lowest }, score
					end
				end
			end
		end
	end
	return best
end

-- the closed laser doors a path goes through, each with the side it comes from
local function doorsOn(path, plot)
	local now, list = workspace:GetServerTimeNow(), {}
	for _, door in kids(plot, "Builds") do
		if string.find(door.Name, "Laser Door$") and door.PrimaryPart and not doorOpen(door, now) then
			local frame, size = door.PrimaryPart.CFrame, door.PrimaryPart.Size
			for i = 2, #path do
				local a, b = frame:PointToObjectSpace(path[i - 1].Position), frame:PointToObjectSpace(path[i].Position)
				if a.Z * b.Z <= 0 and math.abs((a.X + b.X) / 2) < size.X / 2 then
					local side = a.Z ~= 0 and math.sign(a.Z) or -math.sign(b.Z)
					table.insert(list, {
						door = door,
						order = i,
						spot = frame * Vector3.new(0, -size.Y / 2 + 1, side * (size.Z / 2 + 3)),
					})
					break
				end
			end
		end
	end
	table.sort(list, function(x, y)
		return x.order < y.order
	end)
	return list
end

-- the door minigame: tap each time the moving line crosses the green middle, three times
local function playHack(door)
	local gui = playerGui:FindFirstChild("Hacking")
	local meter = child(gui, "Main", "MainFrame", "Meter")
	local line = child(meter, "Pointer", "Line")
	local bar = child(meter, "Bar")
	if not (line and bar) then
		return false
	end
	local screen = workspace.CurrentCamera.ViewportSize
	local free = screen * Vector2.new(0.68, 0.3)
	local p, ps = panel.AbsolutePosition + offset, panel.AbsoluteSize
	if free.X > p.X - 10 and free.X < p.X + ps.X + 10 and free.Y > p.Y - 10 and free.Y < p.Y + ps.Y + 10 then
		free = screen * Vector2.new(0.68, 0.6)
	end
	local last, lastAt, tapped = nil, 0, os.clock() + 0.3
	local till = os.clock() + 18
	while running and enabled and gui.Enabled and os.clock() < till and not alarm do
		if doorOpen(door, workspace:GetServerTimeNow()) then
			break
		end
		local now = os.clock()
		local at = (line.AbsolutePosition.Y + line.AbsoluteSize.Y / 2 - bar.AbsolutePosition.Y) / math.max(bar.AbsoluteSize.Y, 1)
		if last and now > lastAt then
			local speed = (at - last) / (now - lastAt)
			local frame = now - lastAt
			local off = at + speed * frame * 0.5 - 0.5
			if math.abs(speed) < 4 and math.abs(off) < 0.012 + math.abs(speed) * frame * 0.55 and now - tapped > 0.3 then
				tapped = now
				note(string.format("hack tap at %.2f", at))
				task.spawn(function()
					if way then
						tapAt(free.X, free.Y)
					else
						pcall(WAYS.key, Enum.KeyCode.E) -- the minigame also listens to this key
					end
				end)
			end
		end
		last, lastAt = at, now
		RunService.Heartbeat:Wait()
	end
	waitFor(2, function()
		return doorOpen(door, workspace:GetServerTimeNow())
	end)
	waitFor(2, function()
		return not gui.Enabled or not (me.Character and me.Character:GetAttribute("SpeedHack"))
	end)
	return doorOpen(door, workspace:GetServerTimeNow())
end

local function hack(entry)
	local door = entry.door
	say("hacking the door")
	calibrate()
	if not way and not keys then
		return false -- nothing can play the minigame here
	end
	if not goTo(function()
		return door.Parent and entry.spot
	end, 1.5, 40) then
		return false
	end
	for try = 1, 2 do
		if not holdGear("^Hacking") then
			return false
		end
		local prompt
		waitFor(1.5, function()
			prompt = promptNear("HackPrompt", door.PrimaryPart.Position, 16)
			return prompt ~= nil
		end)
		if not prompt or alarm then
			return false
		end
		hold(prompt, 1)
		local gui = playerGui:FindFirstChild("Hacking")
		if waitFor(2, function()
			return gui and gui.Enabled
		end) and playHack(door) then
			return true
		end
	end
	return false
end

local function carryHome()
	say("carrying it home")
	local stands = myStands()
	if stands[1] then
		goTo(function()
			return stands[1].pad.Parent and stands[1].pad.Position
		end, 1, 60, function()
			return me:GetAttribute("StealName") ~= nil
		end)
	end
	waitFor(1, function()
		return me:GetAttribute("StealName") == nil
	end)
end

-- Walking inside a base, in the base's own directions. One search from where you stand gives the way to every pet:
-- around walls and cannons, and over coals, snap traps and mud only when there is no other way.
local CELL = 2
local TURRET = { ["Slingshot Post"] = { 22, 7 }, ["Royal Crossbow"] = { 27, 11 }, ["Dragon Cannon"] = { 32, 10 } } -- range, damage a second

local function footprint(piece, origin)
	local base = piece.PrimaryPart
	if not base then
		return nil
	end
	local at, size = origin:PointToObjectSpace(base.Position), base.Size
	if (piece:GetAttribute("Rotation") or 0) % 2 == 1 then
		return at, size.Z / 2, size.X / 2
	end
	return at, size.X / 2, size.Z / 2
end

local function mapBase(plot, from)
	local origin = plot:GetAttribute("GridOrigin")
	local now = workspace:GetServerTimeNow()
	local price, solid = {}, {} -- cell -> extra cost, cell -> the stand on it, or true
	local danger = { origin = origin, traps = {}, guns = {} }
	local function key(x, z)
		return x * 1000 + z
	end
	local function paint(at, halfX, halfZ, act)
		for x = math.ceil((at.X - halfX) / CELL), math.floor((at.X + halfX) / CELL) do
			for z = math.ceil((at.Z - halfZ) / CELL), math.floor((at.Z + halfZ) / CELL) do
				act(key(x, z))
			end
		end
	end
	for _, piece in kids(plot, "Builds") do
		local at, halfX, halfZ = footprint(piece, origin)
		local name = piece.Name
		local trap = string.find(name, "Coals$") or string.find(name, "Trap$") or string.find(name, "Plate$") or string.find(name, "Patch$")
		local door = string.find(name, "Laser Door$")
		if at and trap then
			-- it can jump over these, so they only cost a detour's worth
			local cost = string.find(name, "Patch$") and 3 or 7
			table.insert(danger.traps, { at, halfX, halfZ })
			paint(at, halfX + 1.5, halfZ + 1.5, function(k)
				price[k] = (price[k] or 0) + cost
			end)
		elseif at and TURRET[name] then
			if name ~= "Royal Crossbow" then -- its bolts are too fast to jump over
				table.insert(danger.guns, { at, TURRET[name][1] })
			end
		end
		if at and not trap and not (door and doorOpen(piece, now)) and not string.find(name, "Dog$") and not string.find(name, "Guard$") and not string.find(name, "Golem$") then
			paint(at, halfX + 1.4, halfZ + 1.4, function(k)
				solid[k] = name == "Pet Stand" and piece or true
			end)
		end
	end

	local here = origin:PointToObjectSpace(from)
	local startX, startZ = math.floor(here.X / CELL + 0.5), math.floor(here.Z / CELL + 0.5)
	local start = key(startX, startZ)
	local cost, back, done = { [start] = 0 }, {}, {}
	local open = { { startX, startZ, start } }
	while #open > 0 do
		local at = 1
		for i = 2, #open do
			if cost[open[i][3]] < cost[open[at][3]] then
				at = i
			end
		end
		local cell = open[at]
		open[at] = open[#open]
		open[#open] = nil
		if not done[cell[3]] then
			done[cell[3]] = true
			local inStand = solid[cell[3]]
			for dx = -1, 1 do
				for dz = -1, 1 do
					local x, z = cell[1] + dx, cell[2] + dz
					local k = key(x, z)
					local block = solid[k]
					local inside = math.abs(x * CELL) <= (math.abs(z * CELL) > 28 and 7 or 28) and math.abs(z * CELL) <= 42
					-- a stand can be entered, not crossed
					local step = inside and not done[k] and block ~= true and (not inStand or cell[3] == start or block == inStand)
					if step and dx ~= 0 and dz ~= 0 and (solid[key(cell[1], z)] or solid[key(x, cell[2])]) then
						step = false
					end
					if step then
						local total = cost[cell[3]] + CELL * math.sqrt(dx * dx + dz * dz) + (price[k] or 0)
						if not cost[k] or total < cost[k] then
							cost[k], back[k] = total, cell
							table.insert(open, { x, z, k })
						end
					end
				end
			end
		end
	end

	-- the way to a cell as corner points
	local function wayTo(x, z)
		local list = { origin:PointToWorldSpace(Vector3.new(x * CELL, 3, z * CELL)) }
		local cell, lastX, lastZ = back[key(x, z)], nil, nil
		while cell do
			local dx, dz = cell[1] - x, cell[2] - z
			if lastX and (dx ~= lastX or dz ~= lastZ) then
				table.insert(list, 1, origin:PointToWorldSpace(Vector3.new(x * CELL, 3, z * CELL)))
			end
			lastX, lastZ, x, z = dx, dz, cell[1], cell[2]
			cell = back[cell[3]]
		end
		return list
	end

	local stands = {}
	for _, piece in kids(plot, "Builds") do
		local at, halfX, halfZ = footprint(piece, origin)
		if at and piece.Name == "Pet Stand" and piece:GetAttribute("Pet") then
			table.insert(stands, { piece, at, halfX, halfZ })
		end
	end
	local function edge(stand, x, z)
		local dx = math.max(math.abs(x * CELL - stand[2].X) - stand[3], 0)
		local dz = math.max(math.abs(z * CELL - stand[2].Z) - stand[4], 0)
		return math.sqrt(dx * dx + dz * dz)
	end

	-- The game lets you grab from 8 studs beside a stand, takes the closest one, and wants to see it. So: the cheapest
	-- cell where this stand is clearly the closest and nothing solid is in between.
	return function(piece)
		local mine
		for _, stand in stands do
			mine = stand[1] == piece and stand or mine
		end
		local cells = {}
		for k in mine and done or {} do
			local x = math.floor(k / 1000 + 0.5)
			local z = k - x * 1000
			local far = edge(mine, x, z)
			if far <= 6 and math.abs(z * CELL) <= 27 and not (price[k] and price[k] > 0) then
				local clear = true
				for _, stand in stands do
					if stand ~= mine and edge(stand, x, z) < far + 2.7 then
						clear = false
						break
					end
				end
				if clear then
					table.insert(cells, { x, z, cost[k] })
				end
			end
		end
		table.sort(cells, function(a, b)
			return a[3] < b[3]
		end)
		local top = mine and piece:GetPivot().Position + Vector3.new(0, 2, 0)
		sight.FilterDescendantsInstances = { me.Character, piece }
		for i = 1, math.min(#cells, 40) do
			local cell = cells[i]
			local eye = origin:PointToWorldSpace(Vector3.new(cell[1] * CELL, 0, cell[2] * CELL))
			eye = Vector3.new(eye.X, from.Y, eye.Z)
			local hit = workspace:Raycast(eye, top - eye, sight)
			if not (hit and hit.Instance.CanCollide) then
				return wayTo(cell[1], cell[2]), cell[3]
			end
		end
		return nil
	end, danger
end

-- Jumping: traps only reach 1.6 studs up, and slow shots aim at where a straight line would take you, so an arc makes
-- them miss. Take off right before a trap, and never land in one.
local AIR = 0.5 -- seconds a jump lasts
local function shouldJump(root, humanoid, danger, way)
	local origin = danger.origin
	local at = origin:PointToObjectSpace(root.Position)
	local ahead = origin:PointToObjectSpace(root.Position + way) - at
	local speed = humanoid.WalkSpeed
	local function trapped(distance)
		local x, z = at.X + ahead.X * distance, at.Z + ahead.Z * distance
		for _, t in danger.traps do
			if math.abs(x - t[1].X) < t[2] + 1.2 and math.abs(z - t[1].Z) < t[3] + 1.2 then
				return true
			end
		end
		return false
	end
	for distance = 0, speed * 0.09 + 1, 0.5 do
		if trapped(distance) then
			return true
		end
	end
	for distance = 1, speed * (AIR + 0.06), 1 do
		if trapped(distance) then
			return false -- stay down until right in front of it
		end
	end
	if danger.grabbing then
		return false -- the grab needs you close to the ground
	end
	for _, gun in danger.guns do
		if flat(at - gun[1]).Magnitude < gun[2] + 2 then
			return true
		end
	end
	return on.Jump
end

-- walks a list of corner points as fast as the game allows; false when it gets stuck
local function runAlong(list, wanted, danger, arrived)
	for i, point in list do
		local mark, markAt = nil, 0
		while true do
			local root, humanoid, character = body()
			if not (root and running and enabled) or not wanted() or (alarm and not me:GetAttribute("StealName")) then
				wish = nil
				return false
			end
			if arrived then
				arrived(root)
			end
			local off = flat(point - root.Position)
			if off.Magnitude < 1.7 then
				break
			end
			if not mark or flat(root.Position - mark).Magnitude > 1.5 then
				mark, markAt = root.Position, os.clock()
			elseif os.clock() - markAt > 1.5 then
				wish = nil
				return false
			elseif os.clock() - markAt > 0.5 then
				humanoid.Jump = true
			end
			coil(humanoid, character, off.Magnitude)
			wish = off.Unit
			-- not for the last steps, so it lands on the pad instead of past it
			if danger and (i < #list or off.Magnitude > 9 or danger.leaving) and shouldJump(root, humanoid, danger, wish)
				or me:GetAttribute("StealName") and hunted(root) then
				humanoid.Jump = true
			end
			task.wait()
		end
	end
	wish = nil
	return true
end

-- once the door is open: the pet worth most after counting what its cannons, guards and traps will do to you
local function choosePet(plot, lowest, from)
	local route, danger = mapBase(plot, from)
	local origin = plot:GetAttribute("GridOrigin")
	local best, bestScore
	local chase = 0
	for _, piece in kids(plot, "Builds") do
		if string.find(piece.Name, "Dog$") or string.find(piece.Name, "Guard$") or string.find(piece.Name, "Golem$") then
			chase += 6
		end
	end
	for _, stand in kids(plot, "Builds") do
		local pet = stand.Name == "Pet Stand" and stand:GetAttribute("Pet")
		local pad = pet and stand:FindFirstChild("MoneyPad", true)
		local value = pet and worth(pet, stand:GetAttribute("PetMutation")) or 0
		if pad and value > lowest * 1.01 and not stand:GetAttribute("StolenBy") and not skipped(stand) then
			local way, cost = route(stand)
			if way then
				local hurt = chase
				for _, piece in kids(plot, "Builds") do
					local gun = TURRET[piece.Name]
					local at = piece:GetPivot().Position
					if gun and math.min(flat(at - way[#way]).Magnitude, flat(at - from).Magnitude) < gun[1] then
						hurt += gun[2]
					end
				end
				local seconds = cost / 37 + 0.8 + cost / 27
				local score = value * math.clamp(1.5 - hurt * seconds / 100, 0.1, 1)
				if not best or score > bestScore then
					best, bestScore = { stand = stand, pad = pad, name = pet, way = way, danger = danger }, score
				end
			end
		end
	end
	if best then
		local at = origin:PointToObjectSpace(best.way[#best.way])
		note(string.format("going for %s from %d, %d, %d corners", best.name, at.X, at.Z, #best.way))
	end
	return best
end

local function steal(target)
	local plot, stand = target.plot, target.stand
	local pad = stand:FindFirstChild("MoneyPad", true)
	say("going to steal " .. target.name)
	local function good()
		return stand.Parent ~= nil and stand:GetAttribute("Pet") == target.name and not stand:GetAttribute("StolenBy")
			and not locked(plot, workspace:GetServerTimeNow())
	end
	local won = false
	local gate = plot:FindFirstChild("Spawn")
	local path = pad and gate and findPath(gate.Position + Vector3.new(0, 2.5, 0), pad.Position)
	local doors = path and doorsOn(path, plot)
	if doors and #doors <= 2 then
		local through = true
		for _, entry in doors do
			through = through and good() and hack(entry)
		end
		local root, humanoid = body()
		if root and through and good() then
			humanoid:UnequipTools()
			local door = root.Position
			local ok, pick = pcall(choosePet, plot, target.lowest, door)
			if not ok then
				note("no map: " .. tostring(pick))
				pick = nil
			end
			if pick then
				stand, pad, target = pick.stand, pick.pad, { name = pick.name, plot = plot }
			end
			say("grabbing " .. target.name)
			rush = true
			local pressed = false
			local there = pick and runAlong(pick.way, good, pick.danger, function(here)
				-- land before the grab, then hold the prompt while still running
				if flat(stand:GetPivot().Position - here.Position).Magnitude < 32 then
					pick.danger.grabbing = true
				end
				local prompt = not pressed and promptNear("StealPrompt", stand:GetPivot().Position, 5)
				if prompt then
					pressed = true
					task.spawn(function()
						hold(prompt, 1)
					end)
				end
			end)
			rush = false
			if pressed then
				waitFor(0.9, function()
					return me:GetAttribute("StealName") ~= nil
				end)
			end
			if pick then
				pick.danger.grabbing, pick.danger.leaving = false, true
			end
			local function leave()
				if pick then -- out the way it came in
					say("carrying it home")
					local out = { door }
					for i = 1, #pick.way - 1 do
						table.insert(out, 1, pick.way[i])
					end
					runAlong(out, function()
						return me:GetAttribute("StealName") ~= nil
					end, pick.danger)
				end
				carryHome()
				won = me:GetAttribute("StealEnd") == "home"
			end
			if me:GetAttribute("StealName") then
				leave()
			elseif there or goTo(function()
				return pad.Parent and pad.Position
			end, pick and 9 or 1.5, 20, good) then
				local _, now = body()
				if now then
					now:UnequipTools()
				end
				for try = 1, 2 do
					local prompt
					waitFor(1, function()
						prompt = promptNear("StealPrompt", stand:GetPivot().Position, 5)
						return prompt ~= nil
					end)
					if not prompt or alarm then
						break
					end
					hold(prompt, try)
					if waitFor(1, function()
						return me:GetAttribute("StealName") ~= nil
					end) then
						leave()
						break
					end
				end
			end
		end
	else
		avoid[stand] = os.clock() + 300 -- no way in
		return
	end
	local root, humanoid = body()
	if root then
		humanoid:UnequipTools()
	end
	if won then
		fails[plot.Name] = nil
	elseif not alarm then
		local times = (fails[plot.Name] and fails[plot.Name].times or 0) + 1
		note("steal failed at " .. plot.Name .. ", stage: " .. main.Text)
		fails[plot.Name] = { times = times, till = os.clock() + math.min((plot == chosen() and 30 or 60) * times, plot == chosen() and 150 or 300) }
	end
end

------------------------------------------------------------------ shops, land, upgrades and rebirth

local nextTry = {} -- job name -> do not try before

local function due(job, wait)
	if (nextTry[job] or 0) > os.clock() then
		return false
	end
	nextTry[job] = os.clock() + wait
	return true
end

-- walks up to one of your own shops and opens its menu
local function openShop(promptName, guiName)
	local plot = myPlot()
	local gate = plot and plot:FindFirstChild("Spawn")
	local prompt = plot and plot:FindFirstChild(promptName, true)
	local gui = playerGui:FindFirstChild(guiName)
	if not (prompt and gate and gui) then
		return nil
	end
	local stall = prompt.Parent.Position
	local shop = prompt.Parent
	while shop.Parent and shop.Parent.Name ~= "Shops" and shop.Parent ~= plot do
		shop = shop.Parent
	end
	local counter = shop:FindFirstChild("CounterTop", true)
	-- in front of the counter, with room to walk away again
	local front = counter and stall + flat(counter.Position - stall).Unit * 7.5 or stall + flat(gate.Position - stall).Unit * 6
	if not goTo(function()
		return front
	end, 1.5, 40) then
		return nil
	end
	hold(prompt, 1)
	return waitFor(1.5, function()
		return gui.Enabled
	end) and gui or nil
end

local function closeMenu(gui)
	local close = gui:FindFirstChild("Close", true)
	for _ = 1, 2 do
		if gui.Enabled and close then
			press(close)
			waitFor(0.8, function()
				return not gui.Enabled
			end)
		end
	end
end

-- scrolls a list so an item sits in its middle
local function scrollTo(list, item)
	local away = item.AbsolutePosition.Y + item.AbsoluteSize.Y / 2 - list.AbsolutePosition.Y - list.AbsoluteSize.Y / 2
	list.CanvasPosition = Vector2.new(0, math.max(0, list.CanvasPosition.Y + away))
	task.wait(0.2)
	local middle = item.AbsolutePosition.Y + item.AbsoluteSize.Y / 2
	return middle > list.AbsolutePosition.Y and middle < list.AbsolutePosition.Y + list.AbsoluteSize.Y
end

-- bag pets that no stand wants
local function junk(stands, tools)
	local worst = math.huge
	for _, stand in stands do
		worst = math.min(worst, stand.worth)
	end
	local list, count = {}, 0
	for _, t in tools do
		if t.worth <= worst then
			table.insert(list, t)
			count += t.count
		end
	end
	return list, count
end

local function sellJunk(list)
	say("selling weak pets")
	local gui = openShop("SellShopPrompt", "Sell Shop")
	if not gui then
		note("sell shop did not open")
		return
	end
	task.wait(0.4)
	local rows = child(gui, "Main", "MainFrame", "List")
	for _, t in list do
		local name = string.gsub(t.tool.Name, " x%d+$", "")
		note("sell row " .. name .. (rows and rows:FindFirstChild(name) and " found" or " missing"))
		local quiet = 0
		for _ = 1, 40 do
			local row = rows and rows:FindFirstChild(name)
			local sell = child(row, "Main", "Sell")
			local label = child(sell, "Label")
			-- the shop hides a sold row instead of removing it, and the next item slides into its place
			if not (sell and row.Visible and label and cash(label.Text) and gui.Enabled and running and enabled and not alarm) or quiet > 2 then
				break
			end
			local before = moneyValue.Value
			if scrollTo(rows, sell) and row.Visible and press(sell) and waitFor(0.8, function()
				return moneyValue.Value > before or not row.Visible
			end) then
				quiet = 0
				task.wait(0.25) -- let the list settle before aiming again
			else
				quiet += 1
			end
		end
	end
	closeMenu(gui)
end

local function buyGear(name)
	say("buying the " .. name)
	local gui = openShop("GearShopPrompt", "Gear Shop")
	if not gui then
		note("gear shop did not open")
		return
	end
	task.wait(0.4)
	local list = child(gui, "Main", "MainFrame", "List")
	local item = child(list, name, "Main", "Options", "Buttons", "Buy")
	local label = child(item, "Label")
	local price = label and cash(label.Text)
	-- the Robux button sits beside this one, so only press with enough cash
	if price and item.Visible and price <= moneyValue.Value and scrollTo(list, item) then
		press(item)
		waitFor(4, function()
			return child(data, "Gear", name) ~= nil -- the game can take a few seconds
		end)
	end
	note(name .. (child(data, "Gear", name) and " bought" or " not bought yet"))
	closeMenu(gui)
end

local function tilePrice(plot)
	local raw = 10000 * 2 ^ (plot:GetAttribute("TilesUnlocked") or 0)
	local unit = 10 ^ (math.floor(math.log10(raw)) - 1)
	return math.round(raw / unit) * unit
end

local function buyLand(plot)
	local origin = plot:GetAttribute("GridOrigin")
	local best, bestFar
	for _, tile in kids(plot, "LockedTiles") do
		local far = not skipped(tile) and flat(tile:GetPivot().Position - origin.Position).Magnitude
		if far and (not best or far < bestFar) then
			best, bestFar = tile, far
		end
	end
	if not best then
		return
	end
	say("buying land " .. short(tilePrice(plot)))
	local before = plot:GetAttribute("TilesUnlocked")
	avoid[best] = os.clock() + 120
	if goTo(function()
		return best:GetPivot().Position
	end, 3, 40) then
		local prompt
		waitFor(1, function()
			prompt = promptNear("UnlockPrompt", best:GetPivot().Position, 12)
			return prompt ~= nil
		end)
		if prompt and tilePrice(plot) <= moneyValue.Value then
			hold(prompt, 1)
			waitFor(1.5, function()
				return plot:GetAttribute("TilesUnlocked") ~= before
			end)
		end
	end
end

local function buyUpgrades(plot)
	local owned = data:FindFirstChild("Upgrades")
	local prompt = plot:FindFirstChild("UpgradesPrompt", true)
	local gui = playerGui:FindFirstChild("NodeTreeGui")
	if not (owned and prompt and gui) then
		return
	end
	say("buying upgrades")
	if not goTo(function()
		return prompt.Parent.Position
	end, 6, 40) then
		return
	end
	hold(prompt, 1)
	if not waitFor(1.5, function()
		return gui.Enabled
	end) then
		return
	end
	task.wait(0.8)
	local tried = {}
	local screen = workspace.CurrentCamera.ViewportSize
	for _ = 1, 12 do
		local best, bestPrice
		for _, node in kids(gui, "MainFrame") do
			local label = node:IsA("GuiObject") and node.Visible and node:FindFirstChild("UpgradePrice", true)
			local price = label and cash(label.Text)
			local middle = price and node.AbsolutePosition + node.AbsoluteSize / 2 + offset
			if price and not tried[node] and not owned:FindFirstChild(node.Name) and price <= moneyValue.Value * 0.3
				and middle.X > 20 and middle.X < screen.X - 20 and middle.Y > 20 and middle.Y < screen.Y - 20
				and (not best or price < bestPrice) then
				best, bestPrice = node, price
			end
		end
		if not best or alarm or not (running and enabled) then
			break
		end
		tried[best] = true
		press(best)
		waitFor(1, function()
			return owned:FindFirstChild(best.Name) ~= nil
		end)
		task.wait(0.3)
	end
	closeMenu(gui)
end

local function rebirthButton()
	return child(playerGui, "Rebirth", "Main", "MainFrame", "Rebirth")
end

local function tryRebirth()
	local gui = playerGui:FindFirstChild("Rebirth")
	local tab = child(playerGui, "Main", "Tabs", "Rebirth")
	local item = rebirthButton()
	if not (gui and tab and item) then
		return
	end
	say("rebirthing")
	local before = me:GetAttribute("Rebirths")
	if not gui.Enabled then
		press(tab)
	end
	if waitFor(1.5, function()
		return gui.Enabled and item.Visible
	end) then
		task.wait(0.5)
		press(item)
		waitFor(12, function()
			return me:GetAttribute("Rebirths") ~= before
		end)
		task.wait(3)
	end
	if gui.Enabled then
		press(tab)
	end
end

local BATS = { { "Stone Bat", 1e4 }, { "Steel Bat", 3.5e4 }, { "Golden Bat", 1.2e5 }, { "Diamond Bat", 4.3e5 }, { "Magma Bat", 1.5e6 } }

-- the best bat this rebirth allows, once it costs little
local function betterBat(have, money)
	for i = math.min(have, #BATS), 1, -1 do
		local name, price = BATS[i][1], BATS[i][2]
		if child(data, "Gear", name) then
			return nil
		end
		if price * 4 <= money then
			return name
		end
	end
	return nil
end

-- works toward the next rebirth; true when it did something
local function progress(plot, stands, income, idle)
	local have = me:GetAttribute("Rebirths") or 0
	local goal = REBIRTH[have + 1]
	local money = moneyValue.Value
	if not goal then
		return false
	end
	local ready = true
	if goal.Tiles and (plot:GetAttribute("TilesUnlocked") or 0) < goal.Tiles then
		ready = false
		if tilePrice(plot) <= money and due("land", 15) then
			buyLand(plot)
			return true
		end
	end
	if goal.Bat and not child(data, "Gear", goal.Bat) then
		ready = false
		if money >= 10000 and due("bat", 90) then
			buyGear(goal.Bat)
			return true
		end
	end
	local owned = data:FindFirstChild("Upgrades")
	if goal.Upgrades and owned and #owned:GetChildren() < goal.Upgrades then
		ready = false
		if money > 20000 and due("upgrades", 120) then
			buyUpgrades(plot)
			return true
		end
	end
	if goal.Defenses and (me:GetAttribute("RebirthGoalDefenses") or plot:GetAttribute("BuiltDefenses") or 0) < goal.Defenses then
		ready = false -- the Build job works on it
	end
	for _, stand in stands do
		found[stand.model:GetAttribute("Pet") or ""] = true
	end
	for _, piece in kids(plot, "Builds") do
		found["build " .. piece.Name] = true
	end
	for _, kind in { "Pets", "Builds" } do
		local count = me:GetAttribute("RebirthGoal" .. kind)
		seek[kind] = goal[kind] ~= nil and count ~= nil and count < goal[kind]
		if seek[kind] then
			ready = false -- collected along the way: cheap new pets, and new pieces while rolling
		end
	end
	local now = have > 0 and REBIRTH[have][2] or 1
	local gain = income * (goal[2] / now - 1)
	-- cash is lost but upgrades stay, so spend some first when there is plenty
	if ready and money > goal[1] * 3 and owned and #owned:GetChildren() < 11 and due("upgrades", 600) then
		buyUpgrades(plot)
		return true
	end
	if ready and money >= goal[1] and (idle or money <= goal[1] * 3 or money / math.max(gain, 1) < 900) and due("rebirth", 60) then
		tryRebirth()
		return true
	end
	return false
end

------------------------------------------------------------------ build: stands, defenses and traps

-- Everything here is in the base's own directions: the doors are at z = -30 and 30, the stands along x = -22 and 22.
-- { where the piece goes, where to stand, which way to look }
local SPOTS = {
	Stand = {
		{ -22, 12, -11, 12, -1, 0 }, { 22, 12, 11, 12, 1, 0 }, { -22, -12, -11, -12, -1, 0 }, { 22, -12, 11, -12, 1, 0 },
	},
}
local KIND = { Trap = "Traps", Turret = "Defenses", Guard = "Defenses" }

local pieces, byPrice = {}, {} -- defense name -> { kind, price }, and price -> name
do
	local all = child(shared, "Assets", "Placeables")
	local seen = {}
	for _, folder in all and all:GetChildren() or {} do
		for _, item in folder:GetChildren() do
			local price, family = item:FindFirstChild("Price"), item:FindFirstChild("Family")
			if price then
				seen[price.Value] = (seen[price.Value] or 0) + 1
				byPrice[price.Value] = item.Name
				local kind = family and KIND[family.Value]
				if folder.Name == "Defenses" and kind then
					pieces[item.Name] = { kind = kind, price = price.Value }
				end
			end
		end
	end
	for price, times in seen do
		if times > 1 then
			byPrice[price] = nil -- two things cost this, so the price does not tell them apart
		end
	end
end

local badSpot = {} -- spot -> not before

-- The game slides a piece to the nearest place it allows, so aim for the emptiest part of the floor each time.
-- The middle stays free of stands, and the game itself keeps a way open to everything.
local function emptiest(plot, origin)
	local taken = {}
	for _, piece in kids(plot, "Builds") do
		local at, halfX, halfZ = footprint(piece, origin)
		if at then
			table.insert(taken, { at, halfX, halfZ })
		end
	end
	local function gap(x, z, half)
		local least = math.huge
		for _, t in taken do
			least = math.min(least, math.max(math.abs(x - t[1].X) - t[2], math.abs(z - t[1].Z) - t[3]) - half)
		end
		return least
	end
	local best, bestGap
	for x = -10, 10, 2 do
		for z = -22, 22, 2 do
			local id = x * 100 + z
			local space = (badSpot[id] or 0) < os.clock() and gap(x, z, 4) or -99
			if space > -2.5 and (not best or space > bestGap) then
				for _, way in { { 1, 0 }, { -1, 0 }, { 0, 1 }, { 0, -1 } } do
					local standX, standZ = x - way[1] * 8.5, z - way[2] * 8.5
					if math.abs(standX) < 15 and math.abs(standZ) < 26 and gap(standX, standZ, 1) > 0.3 then
						best, bestGap = { x, z, standX, standZ, way[1], way[2], id = id }, space
						break
					end
				end
			end
		end
	end
	return best
end

local function freeSpot(plot, kind)
	if kind ~= "Stand" then
		return emptiest(plot, plot:GetAttribute("GridOrigin"))
	end
	local origin = plot:GetAttribute("GridOrigin")
	for _, spot in SPOTS[kind] or {} do
		local free = (badSpot[spot] or 0) < os.clock()
		for _, piece in free and kids(plot, "Builds") or {} do
			local at = origin:PointToObjectSpace(piece:GetPivot().Position)
			local wall = string.find(piece.Name, "Wall$") or string.find(piece.Name, "Door$")
			if not wall and math.abs(at.X - spot[1]) < 7 and math.abs(at.Z - spot[2]) < 7 then
				free = false
				break
			end
		end
		if free then
			return spot
		end
	end
	return nil
end

-- something in the bag that can be placed, and where
local function nextPiece(plot)
	for _, where in { me:FindFirstChild("Backpack"), me.Character } do
		for _, tool in where:GetChildren() do
			local name = tool:IsA("Tool") and tool:GetAttribute("Placeable")
			local kind = name == "Pet Stand" and "Stand" or (name and pieces[name] and pieces[name].kind)
			local full = kind and kind ~= "Stand"
				and (plot:GetAttribute("Built" .. kind) or 0) >= (plot:GetAttribute("Max" .. kind) or 4)
			local spot = kind and not full and freeSpot(plot, kind)
			if spot then
				return tool, spot, name
			end
		end
	end
	return nil
end

local perPixel = nil -- how far the camera turns for one pixel of swiping

-- turns the camera with a swipe, like a finger would, until it looks along a direction
local function lookAlong(direction)
	local camera = workspace.CurrentCamera
	local function away()
		local look = flat(camera.CFrame.LookVector)
		return math.atan2(look.X * direction.Z - look.Z * direction.X, look.X * direction.X + look.Z * direction.Z)
	end
	for _ = 1, 12 do
		local before = away()
		if math.abs(before) < 0.15 then
			return true
		end
		if alarm or not (running and enabled) then
			return false
		end
		local pixels = math.clamp(perPixel and before / perPixel or 60, -130, 130)
		local screen = camera.ViewportSize
		local x, y = screen.X * 0.68, screen.Y * 0.3
		local p, ps = panel.AbsolutePosition + offset, panel.AbsoluteSize
		if y > p.Y - 10 and y < p.Y + ps.Y + 10 and x + 140 > p.X and x - 140 < p.X + ps.X then
			y = screen.Y * 0.6 -- a swipe on the panel would drag it instead
		end
		input:SendTouchEvent(FINGER, 0, x, y)
		for i = 1, 8 do
			task.wait(0.02)
			input:SendTouchEvent(FINGER, 1, x + pixels * i / 8, y)
		end
		task.wait(0.05)
		input:SendTouchEvent(FINGER, 2, x + pixels, y)
		task.wait(0.15)
		local turned = before - away()
		turned = math.atan2(math.sin(turned), math.cos(turned))
		if math.abs(turned) > 0.03 then
			perPixel = turned / pixels
		end
	end
	if math.abs(away()) < 0.5 then
		return true -- close enough, the game slides the piece to a place that fits
	end
	note("could not turn the camera")
	return false
end

local function countOf(plot, name)
	local count = 0
	for _, piece in kids(plot, "Builds") do
		if piece:GetAttribute("Item") == name then
			count += 1
		end
	end
	return count
end

local function put(plot, tool, spot, name)
	say("placing a " .. name)
	calibrate()
	if way ~= "touch" then
		return
	end
	local origin = plot:GetAttribute("GridOrigin")
	badSpot[spot.id or spot] = os.clock() + 240
	if not goTo(function()
		return origin:PointToWorldSpace(Vector3.new(spot[3], 3, spot[4]))
	end, 1, 25) then
		return
	end
	local ahead = origin:VectorToWorldSpace(Vector3.new(spot[5], 0, spot[6]))
	if not lookAlong(ahead) then
		return
	end
	local root, humanoid, character = body()
	if not (root and tool.Parent) then
		return
	end
	humanoid:EquipTool(tool)
	local before = countOf(plot, name)
	local item = child(playerGui, "Placement", "Main", "Buttons", "Place")
	local done = false
	for _ = 1, 3 do
		local shown = waitFor(1.5, function()
			return item and child(playerGui, "Placement", "Main").Visible
				and item.AbsolutePosition.X + item.AbsoluteSize.X < workspace.CurrentCamera.ViewportSize.X
		end)
		if not shown or tool.Parent ~= character or alarm then
			break
		end
		task.wait(0.3) -- let it slide in
		press(item)
		done = waitFor(1.5, function()
			return countOf(plot, name) > before
		end)
		if done then
			break
		end
	end
	note(string.format("%s at %d, %d: %s", name, spot[1], spot[2], done and "placed" or "did not fit"))
	root, humanoid = body()
	if root then
		humanoid:UnequipTools()
	end
end

-- how many more of a kind the base can use, counting what is in the bag
local function room(plot, kind)
	local most = plot:GetAttribute("Max" .. kind) or 4
	local have = plot:GetAttribute("Built" .. kind) or 0
	for _, where in { me:FindFirstChild("Backpack"), me.Character } do
		for _, tool in where:GetChildren() do
			local piece = pieces[tool:GetAttribute("Placeable") or ""]
			if piece and piece.kind == kind then
				have += tool:GetAttribute("Count") or 1
			end
		end
	end
	return most - have
end

-- rolling is free; only the piece you keep costs cash
local function roll(plot, lowest)
	local button = child(plot, "RollStation", "Button", "Press")
	local prompt = button and button:FindFirstChild("RollPrompt")
	local plate = child(plot, "RollStation", "Turntable", "Plate")
	if not (button and plate) then
		return
	end
	say("rolling for defenses")
	local middle = (button.Position + plate.Position) / 2
	if not goTo(function()
		return middle
	end, 6, 30) then
		return
	end
	local till, rolls = os.clock() + 40, 0
	while running and enabled and on.Build and not alarm and os.clock() < till do
		local root, humanoid = body()
		if not root or bestBuy(root, humanoid, lowest) then
			break -- a good pet walked onto the island
		end
		local prize = workspace:FindFirstChild("ROLL_REVEAL_" .. plot.Name)
		local offer = prize and prize:FindFirstChild("BuyPiecePrompt", true)
		local price = offer and cash(offer.ObjectText)
		local name = price and byPrice[price]
		local piece = name and pieces[name]
		local useful = piece and room(plot, piece.kind) > 0 and price <= moneyValue.Value * 0.4
		local new = name and seek.Builds and not found["build " .. name] and price <= moneyValue.Value * CHEAP
		if (useful or new) and not skipped(offer) then
			say("buying a " .. name)
			avoid[offer] = os.clock() + 30
			-- too little cash would open a Robux offer, so check again while holding
			hold(offer, 1, function()
				return offer.Parent ~= nil and price <= moneyValue.Value
			end)
			waitFor(2, function()
				return offer.Parent == nil
			end)
			found["build " .. name] = true
			note("bought " .. name)
			say("rolling for defenses")
			if not seek.Builds and room(plot, "Defenses") <= 0 and room(plot, "Traps") <= 0 then
				return
			end
		else
			prompt = button:FindFirstChild("RollPrompt")
			if prompt and prompt.Enabled then
				rolls += 1
				hold(prompt, 1)
				waitFor(1, function()
					return not prompt.Enabled
				end)
				waitFor(12, function()
					local new = workspace:FindFirstChild("ROLL_REVEAL_" .. plot.Name)
					local seen = new and new:FindFirstChild("BuyPiecePrompt", true)
					return alarm or (seen ~= nil and seen ~= offer) or (prompt.Enabled and seen == nil)
				end)
			else
				task.wait(0.2)
			end
		end
	end
	note("rolled " .. rolls .. " times")
end

local lastRoll = os.clock()

-- true when it did something
local function build(plot, lowest, atHome, money, target)
	-- there is always something to buy or steal, so after a while rolling for the rebirth gets its turn anyway
	if seek.Builds and money >= 1e5 and os.clock() - lastRoll > 120 then
		lastRoll = os.clock()
		roll(plot, math.huge)
		lastRoll = os.clock()
		return true
	end
	if not atHome then
		return false
	end
	local tool, spot, name = nextPiece(plot)
	if tool and due("put", 3) then
		put(plot, tool, spot, name)
		return true
	end
	if not target and money >= 1e4 and (seek.Builds or room(plot, "Defenses") > 0 or room(plot, "Traps") > 0) and due("roll", 75) then
		roll(plot, lowest)
		return true
	end
	return false
end

local function think()
	local root, humanoid = body()
	if not root then
		say("waiting to respawn")
		task.wait(0.5)
		return
	end
	if me:GetAttribute("TutorialStep") then
		say("finish the tutorial first")
		task.wait(0.5)
		return
	end
	local stands, tools = myStands(), myTools()
	if #stands == 0 then
		say("looking for your base")
		task.wait(0.5)
		return
	end

	if me:GetAttribute("StealName") then
		carryHome()
		return
	end
	if alarm then
		chase(alarm)
		alarm = nil
		return
	end

	-- 1: a pet in the bag that beats the worst stand
	table.sort(stands, function(a, b)
		return a.worth < b.worth
	end)
	for _, stand in stands do
		if tools[1] and not skipped(stand.model) then
			if tools[1].worth > stand.worth * 1.01 then
				place(tools[1].tool, stand)
				return
			end
			break
		end
	end

	-- 2: lots of cash waiting at home
	local waiting, income = 0, 0
	for _, stand in stands do
		waiting += pot(stand)
		income += stand.model:GetAttribute("PetRate") or 0
	end
	local money = moneyValue.Value
	local home = stands[1].pad.Position
	local atHome = flat(root.Position - ISLAND).Magnitude > ISLAND_SIZE + 20 and flat(root.Position - home).Magnitude < 90
	local rested = os.clock() - lastRound
	if rested > 8 and (waiting > 2 * money + 50 or (atHome and rested > ROUND and waiting > 5)) then
		collect(math.max(1, waiting * 0.02))
		return
	end
	if atHome then
		lockBase()
		if alarm then
			return
		end
	end

	-- 3: sell weak pets, rebirth and what it needs
	local plot = myPlot()
	local weak, weakCount = junk(stands, tools)
	if on.Sell and atHome and weakCount >= 4 and due("sell", 90) then
		sellJunk(weak)
		return
	end
	local list, walking = slots(stands, tools)
	local target = bestBuy(root, humanoid, list[1] or 0)
	if (on.Defend or on.Steal) and plot and (me:GetAttribute("Rebirths") or 0) >= 1 and money >= 5000
		and not child(data, "Gear", "Speed Coil") and due("coil", 120) then
		buyGear("Speed Coil")
		return
	end
	local bat = on.Defend and betterBat(me:GetAttribute("Rebirths") or 0, money)
	if bat and due("better bat", 120) then
		buyGear(bat)
		return
	end
	local prize = on.Steal and humanoid.Health > 70 and holdable() and not (checked and not way and not keys) and bestSteal(list[1] or 0)
	if on.Build and plot and build(plot, list[1] or 0, atHome, money, target or prize) then
		return
	end
	if on.Rebirth and plot and progress(plot, stands, income, not target and walking == 0) then
		return
	end

	-- 4: the best pet on the island, or a better one in somebody's base
	if prize and (chosen() or not target or worth(target:GetAttribute("Pet"), target:GetAttribute("Mutation")) < prize.value) then
		steal(prize)
		return
	end
	target = target or newPet(root, humanoid)
	if target then
		buy(target)
		return
	end

	-- 5: nothing to buy: meet the pets coming home, fetch cash, or wait on the island
	if walking > 0 or (rested > ROUND and waiting > math.max(20, money * 0.02)) then
		if atHome then
			say(string.format("waiting for %d pet%s  %s/s", walking, walking == 1 and "" or "s", short(income)))
			task.wait(0.3)
		else
			say("going home")
			goTo(function()
				return home
			end, 3, 40)
		end
		return
	end
	local wait = ISLAND + flat(home - ISLAND).Unit * 18
	say(string.format("watching for pets  %s/s", short(income)))
	if flat(root.Position - wait).Magnitude > 8 then
		goTo(function()
			return wait
		end, 5, 40, function()
			return bestBuy(root, humanoid, list[1] or 0) == nil
		end)
	else
		task.wait(0.2)
	end
end

------------------------------------------------------------------ start and stop

main = button("Bot: starting...", 34, 218, function()
	enabled = not enabled
	wish, follow = nil, nil
	main.TextColor3 = enabled and GREEN or GRAY
	fold.TextColor3 = main.TextColor3
	say(enabled and "on" or "off")
end)

local WALK = "PetBotWalk"
local function stop()
	running = false
	pcall(function()
		RunService:UnbindFromRenderStep(WALK)
	end)
	for _, c in connections do
		c:Disconnect()
	end
	gui:Destroy()
	env.__pet_bot = nil
end
env.__pet_bot = stop
-- X needs a second tap, and sits away from the - button
local close, sure = nil, 0
close = button("X", 0, 30, function()
	if os.clock() < sure then
		note("closed with X")
		stop()
		return
	end
	sure = os.clock() + 2.5
	close.Text = "X?"
	task.delay(2.5, function()
		close.Text = "X"
	end)
end)
for i, name in { "Defend", "Steal", "Rebirth", "Sell", "Build", "Jump" } do
	local b
	b = button(name, (i - 1) * 48, 46, function()
		on[name] = not on[name]
		b.TextColor3 = on[name] and GREEN or GRAY
	end, 33, 25)
	b.TextSize = 11
	b.TextColor3 = on[name] and GREEN or GRAY
end

local picker
local function others()
	local list = {}
	for _, plot in plots:GetChildren() do
		local owner = plot:GetAttribute("OwnerUserId")
		if owner and owner ~= me.UserId then
			table.insert(list, plot)
		end
	end
	table.sort(list, function(a, b)
		return (a:GetAttribute("Income") or 0) > (b:GetAttribute("Income") or 0)
	end)
	return list
end

local function showPick()
	local plot = chosen()
	if not plot then
		picker.Text, picker.TextColor3 = "Steal from: Auto (tap to choose)", GRAY
		return
	end
	local state = string.format("%d guards", guardsOf(plot))
	local failed = fails[plot.Name]
	if locked(plot, workspace:GetServerTimeNow()) then
		state = "locked"
	elseif failed and failed.till > os.clock() then
		state = "resting"
	end
	local name = string.sub(tostring(plot:GetAttribute("OwnerName")), 1, 14)
	picker.Text = string.format("Steal: %s  %s/s, %s", name, short(plot:GetAttribute("Income") or 0), state)
	picker.TextColor3 = GREEN
end

picker = button("", 0, 286, function()
	local list, at = others(), 0
	local now = chosen()
	for i, plot in list do
		if plot == now then
			at = i
		end
	end
	local pick = list[at + 1]
	env.__pet_bot_target = pick and pick:GetAttribute("OwnerUserId") or nil
	if pick then
		fails[pick.Name] = nil
	end
	showPick()
end, 61, 25)
showPick()

-- the - button folds the menu into one small button, right where it was tapped; + opens it again
local SHRINK_X, SMALL = 256, 54
local small = false
local function setSmall(now)
	if now == small then
		return
	end
	small = now
	local screen, at = gui.AbsoluteSize, panel.Position
	local width, height = small and SMALL or WIDE, small and 30 or TALL
	local x = at.X.Scale * screen.X + at.X.Offset + (small and SHRINK_X or -SHRINK_X)
	local y = at.Y.Scale * screen.Y + at.Y.Offset
	panel.Size = UDim2.fromOffset(width, height)
	panel.Position = UDim2.fromOffset(math.clamp(x, 0, math.max(0, screen.X - width)), math.clamp(y, 0, math.max(0, screen.Y - height)))
	for _, item in panel:GetChildren() do
		if item:IsA("TextButton") then
			item.Visible = not small or item == fold
		end
	end
	fold.Text = small and "+ Bot" or "-"
	fold.Size = UDim2.fromOffset(small and SMALL or 30, 30)
	fold.Position = UDim2.fromOffset(small and 0 or SHRINK_X, 0)
	env.__pet_bot_spot, env.__pet_bot_small = panel.Position, small
end
fold = button("-", SHRINK_X, 30, function()
	setSmall(not small)
end)
if env.__pet_bot_small then
	-- the saved place is the small button's, so do not move it again
	local spot = panel.Position
	setSmall(true)
	panel.Position, env.__pet_bot_spot = spot, spot
end

-- watches for thieves while the bot is busy with something else
task.spawn(function()
	while running do
		if enabled and not defending then
			local ok, thief = pcall(findThief)
			alarm = ok and thief and os.clock() > restUntil and thief or nil
		end
		pcall(showPick)
		task.wait(0.25)
	end
end)

-- after the game's own movement controls, so the bot's steps win while it has somewhere to go
RunService:BindToRenderStep(WALK, Enum.RenderPriority.Last.Value, function()
	if not (running and enabled) then
		return
	end
	local root, humanoid = body()
	if not root then
		return
	end
	local way = wish
	if follow then
		local spot = follow()
		local off = spot and flat(spot - root.Position)
		way = off and off.Magnitude > 4 and off.Unit or nil
	end
	if way then
		humanoid:Move(way, false)
	end
end)

-- Roblox drops players who do not touch the screen for 20 minutes
pcall(function()
	local user = game:GetService("VirtualUser")
	table.insert(connections, me.Idled:Connect(function()
		if enabled then
			user:CaptureController()
			user:ClickButton2(Vector2.zero)
		end
	end))
end)

local complained = false
while running do
	if enabled then
		local ok, problem = pcall(think)
		if not ok and running then
			wish, follow, defending = nil, nil, false
			if not complained then
				complained = true
				warn("[pet bot] " .. tostring(problem))
			end
			say("error, see console")
			task.wait(1)
		end
	else
		task.wait(0.2)
	end
	task.wait(0.03)
end
