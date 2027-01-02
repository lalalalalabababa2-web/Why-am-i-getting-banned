-- Break and Steal bot v1.28 (Roblox place 125730095621404, Luau, any executor, touch screen)
-- Vault: breaks a wall on the side the guard cannot see, takes the best loot your bag can carry, plants the bomb,
-- climbs out through the roof and runs home. If the guard catches you it picks the loot up again. Place: puts loot on your stands and swaps out the worst.
-- Collect: walks over your cash pads. Bag: buys the next loot bag with cash. Bank: buys bank upgrades on the glowing pad, upstairs too.
-- Defend: buys turrets with cash and puts them on your empty pads, bats anyone who breaks into your base, and chases anyone
-- carrying your loot. Once your base earns well it stays home to guard it, and only leaves for loot that is worth the risk.
-- It walks, swings your hammer, holds the game's own prompts and taps the screen: no remotes, no hooks.
-- It never presses a Robux button. Drag the panel anywhere; - shrinks it to one button, X twice closes it.

local Players = game:GetService("Players")
local RunService = game:GetService("RunService")
local UserInputService = game:GetService("UserInputService")
local PathfindingService = game:GetService("PathfindingService")
local GuiService = game:GetService("GuiService")
local me = Players.LocalPlayer
local playerGui = me:WaitForChild("PlayerGui")

local env = getgenv and getgenv() or _G
if env.__heist_bot then
	env.__heist_bot() -- remove an earlier copy
end

local VERSION = "v1.28"
local FINGER = 7 -- touch id for the bot's taps, away from your real fingers
local ROUND = 45 -- seconds between walks around your own cash pads
local GUARD = 100000 -- from this income per second on, the base is worth guarding
local WORTH = 0.2 -- and only loot earning at least this share of it is worth leaving for
local BETTER = 1.2 -- loot must earn this many times the item it replaces
local BAGS = { -- cash prices
	{ "Ice", 4500 }, { "Royal", 17000 }, { "Toxic", 35000 }, { "Ocean", 2e7 }, { "YinYang", 1e8 }, { "Ancient", 3.5e8 },
	{ "Angel", 9e9 }, { "Candy", 1.7e12 }, { "Cyber", 6.5e12 }, { "Void", 2.6e13 }, { "AngelDemon", 7.5e13 },
	{ "Dragon", 2.2e14 }, { "Christmas", 6.4e14 }, { "EnchantedForest", 1.9e15 },
}
local TURRETS = { -- cash prices, cheapest first
	{ "Turret", 17000 }, { "Minigun", 35000 }, { "AirCannon", 8.5e6 }, { "Dog", 8.5e7 }, { "Freeze", 1.5e10 },
	{ "Magnet", 2.2e11 }, { "Missile", 3e12 }, { "Dragon", 9e13 },
}

local on = env.__heist_bot_on or { Vault = true, Place = true, Collect = true, Bag = true, Bank = true, Defend = true }
if on.Defend == nil then
	on.Defend = true -- settings kept from v1.0
end
env.__heist_bot_on = on

local middle = workspace:WaitForChild("MiddleStuff", 10)
local vault = middle and middle:WaitForChild("Vault", 10)
local interior = vault and vault:WaitForChild("Interior", 10)
assert(interior, "Run this inside Break and Steal")

local running, enabled = true, true
local connections = {}
local wish -- direction the bot walks in
local alarm -- the player who has your loot, kept up to date by a watcher
local atRisk, stake = 0, 0 -- income of what the thief is after, income of what you are out to get
local chasing, busy = false, false -- busy: inside the vault, where nothing may interrupt
local onLadder = false -- climbing on purpose
local look -- where the camera has to look while climbing your own ladder

local function hunted() -- drop the current job and go after a thief
	return alarm ~= nil and atRisk >= stake * 0.5 and on.Defend and not chasing and not busy and me:GetAttribute("CarryingStolenItem") ~= true
end

------------------------------------------------------------------ panel

local gui = Instance.new("ScreenGui")
gui.Name = "HelperHeistBot"
gui.ResetOnSpawn = false
gui.Parent = gethui and gethui() or game:GetService("CoreGui")

local GREEN, GRAY = Color3.fromRGB(110, 230, 130), Color3.fromRGB(150, 150, 150)
local panel = Instance.new("Frame")
local WIDE, TALL = 286, 58
panel.Size = UDim2.fromOffset(WIDE, TALL)
panel.Position = env.__heist_bot_spot or UDim2.new(0.5, -143, 0, 60)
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
			env.__heist_bot_spot = panel.Position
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
	local line = VERSION .. ": " .. text
	if main.Text ~= line then
		main.Text = line
	end
end

local log = env.__heist_bot_log or {} -- what the bot found out, for debugging; kept when the script runs again
env.__heist_bot_log = log

local function note(text)
	if #log >= 200 then
		table.remove(log, 1)
	end
	table.insert(log, string.format("%.1f %s", os.clock(), text))
end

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
	sight.FilterDescendantsInstances = { character, workspace:FindFirstChild("VaultLoot_Local") }
	local ahead = way.Magnitude > 0.1 and way.Unit or Vector3.new(1, 0, 0)
	local side = Vector3.new(-ahead.Z, 0, ahead.X)
	for _, height in { -2.3, -1.5, -0.7, -0.2, 0.3, 1 } do -- low railings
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
		if not ground or ground.Instance.Name == "WaterFill" or not ground.Instance.CanCollide then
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

-- Walking into a ladder makes you climb it. Unless that is the plan: let go, and step sideways around it.
local dodge = 1
local function letGo(humanoid, way)
	if onLadder or busy or humanoid:GetState() ~= Enum.HumanoidStateType.Climbing then
		return false
	end
	dodge = -dodge
	humanoid.Jump = true
	wish = -way
	task.wait(0.25)
	wish = Vector3.new(-way.Z, 0, way.X) * dodge
	task.wait(0.45)
	return true
end

-- Walks to where() until it is `near` studs away. Gives up when told to, when stuck, or out of time.
local function goTo(where, near, seconds, wanted)
	local started = os.clock()
	local path, step, aimed, pathAt = nil, 1, nil, -10
	local markAt, markTime, stuck = nil, 0, 0
	local straight, straightAt = false, -1
	local first, runner = body()
	local goal = first and where()
	if goal and not chasing and flat(goal - first.Position).Magnitude > 40 then
		runner:UnequipTools() -- holding something makes you slower
	end
	while running and enabled and os.clock() - started < seconds do
		local root, humanoid, character = body()
		local target = where()
		if not (root and target) or hunted() or (wanted and not wanted()) then
			break
		end
		local now, here = os.clock(), root.Position
		local way = flat(target - here)
		if way.Magnitude <= near then
			wish = nil
			return true
		end
		if letGo(humanoid, way.Unit) then
			path, straightAt = nil, -1
			continue
		end
		if not markAt or flat(here - markAt).Magnitude > 2 then
			markAt, markTime = here, now
		elseif now - markTime > 0.7 then
			stuck += 1
			markTime, path = now, nil
			if stuck > 8 then
				note(string.format("stuck at %d, %d, %d while: %s", here.X, here.Y, here.Z, main.Text))
				break
			end
			humanoid.Jump = true
			if stuck % 2 == 0 then
				wish = wayOut(here, way.Unit, character) or way.Unit
				task.wait(0.5)
				continue
			end
		end
		if now - straightAt > 0.2 then
			straight, straightAt = clearWay(here, target, character), now
		end
		if straight then
			wish, path = way.Unit, nil
		else
			if (not path or flat(target - aimed).Magnitude > 7) and now - pathAt > 0.5 then
				pathAt = now
				local found = findPath(here, target)
				if found then
					path, step, aimed = found, 2, target
				end
				root = body()
				if not root then
					break
				end
				here = root.Position
			end
			local point = path and path[step]
			while point and flat(point.Position - here).Magnitude < 2.5 do
				step += 1
				point = path[step]
			end
			if point and point.Action == Enum.PathWaypointAction.Jump and flat(point.Position - here).Magnitude < 5 then
				humanoid.Jump = true
			end
			wish = point and flat(point.Position - here).Unit or way.Unit
		end
		task.wait(0.05)
	end
	wish = nil
	return false
end

-- walks a straight line, for doors only the owner can pass and holes the path finder does not know
local function walk(target, near, seconds, wanted)
	local till, lastAt, lastTime = os.clock() + seconds, nil, 0
	while running and enabled and os.clock() < till do
		local root, humanoid = body()
		if not root or hunted() or (wanted and not wanted()) then
			break
		end
		local way = flat(target - root.Position)
		if way.Magnitude <= near then
			wish = nil
			return true
		end
		if letGo(humanoid, way.Unit) then
			continue
		end
		if not lastAt or flat(root.Position - lastAt).Magnitude > 1.5 then
			lastAt, lastTime = root.Position, os.clock()
		elseif os.clock() - lastTime > 0.35 then
			humanoid.Jump, lastTime = true, os.clock()
		end
		wish = way.Unit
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

local function press(item, nudge)
	local spot, size = item.AbsolutePosition, item.AbsoluteSize
	if size.X < 4 or size.Y < 4 then
		return false
	end
	calibrate()
	if not way then
		return false
	end
	local p, ps = panel.AbsolutePosition, panel.AbsoluteSize
	local at = spot + size / 2 + (nudge or Vector2.new(0, 0))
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

------------------------------------------------------------------ prompts

local SAFE = { ["Place item"] = true, ["Pick up"] = true, Take = true, Plant = true, Open = true }

-- holds a prompt like a finger would. Only the free ones: "Skip Wait!" and "Protect Item" cost Robux.
local function hold(prompt, ok)
	if not (SAFE[prompt.ActionText] and prompt.Enabled) or prompt:GetAttribute("PriceKey") then
		return false
	end
	-- next to each other, only the nearest prompt reacts; this one should react too while it is held
	local before = prompt.Exclusivity
	prompt.Exclusivity = Enum.ProximityPromptExclusivity.AlwaysShow
	task.wait(0.1)
	prompt:InputHoldBegin()
	local till = os.clock() + prompt.HoldDuration + 0.15
	while os.clock() < till and prompt.Parent and SAFE[prompt.ActionText] and not (ok and ok()) do
		task.wait()
	end
	prompt:InputHoldEnd()
	prompt.Exclusivity = before
	return true
end

------------------------------------------------------------------ your bank

local function attribute(name)
	return me:GetAttribute(name)
end

local function myPlot()
	local id = attribute("PlotId")
	local plot = id and workspace:FindFirstChild(id)
	return plot and plot:GetAttribute("OwnerUserId") == me.UserId and plot or nil
end

local function floorOf(plot)
	local best
	for _, part in plot:GetChildren() do
		if part.Name == "PlotBase" and part:IsA("BasePart") and (not best or part.Size.X * part.Size.Z > best.Size.X * best.Size.Z) then
			best = part
		end
	end
	return best
end

local function inside(plot, who)
	local root = who or body()
	for _, part in plot:GetChildren() do
		if root and part.Name == "PlotBase" and part:IsA("BasePart") then
			local at = part.CFrame:PointToObjectSpace(root.Position)
			if math.abs(at.X) < part.Size.X / 2 and math.abs(at.Z) < part.Size.Z / 2 and at.Y > 0 and at.Y < 20 then
				return true
			end
		end
	end
	return false
end

local function doorway(plot)
	local door, floor, spawn = plot:FindFirstChild("Laser0"), floorOf(plot), plot:FindFirstChild("PlotSpawn")
	if not (floor and spawn) then
		return nil
	end
	local middle = door and door.Position or (floor.Position + spawn.Position) / 2
	local inward = flat(floor.Position - middle).Unit
	return middle - inward * 11, middle + inward * 9
end

local function goHome(plot, wanted)
	if inside(plot) then
		return true
	end
	local front, back = doorway(plot)
	return front and goTo(function()
		return front
	end, 5, 45, wanted) and walk(back, 3, 8, wanted) and inside(plot)
end

local function goOut(plot)
	if not inside(plot) then
		return true
	end
	local front, back = doorway(plot)
	if not front then
		return false
	end
	goTo(function()
		return back
	end, 4, 12)
	return walk(front, 3, 8)
end

local function rate(thing)
	return thing:GetAttribute("CashPerSecond") or 0
end

local bankLadder, upstairs, goUp, goDown -- further down

local function stands(plot)
	local list = {}
	for _, stand in plot:GetChildren() do
		local origin = string.match(stand.Name, "^Stand%d+$") and stand:FindFirstChild("ItemOrigin")
		local prompt = origin and origin:FindFirstChild("PlaceStandItem")
		if prompt and stand:FindFirstChild("CollectPad") and (math.abs(origin.Position.Y - floorOf(plot).Position.Y) < 12
			or (stand:GetAttribute("FloorLevel") == 2 and bankLadder(plot))) then
			table.insert(list, { high = stand:GetAttribute("FloorLevel") == 2, model = stand, prompt = prompt, pad = stand.CollectPad, at = origin.Position,
				full = stand:GetAttribute("Occupied") == true, rate = rate(stand), cash = stand:GetAttribute("PendingCash") or 0,
				safe = stand:GetAttribute("Occupied") == true and rate(stand) == 0 })
		end
	end
	return list
end

-- loot in your backpack or hand, best first
local function loot()
	local list = {}
	for _, holder in { me:FindFirstChildOfClass("Backpack"), me.Character } do
		for _, tool in holder:GetChildren() do
			if tool:IsA("Tool") and tool:GetAttribute("InventoryItemId") then
				table.insert(list, tool)
			end
		end
	end
	table.sort(list, function(a, b)
		return rate(a) > rate(b)
	end)
	return list
end

-- a spot on the aisle side of a stand
local function besides(stand)
	local pad = stand.pad.Position
	return pad + flat(pad - stand.at).Unit * 1.5
end

local resting = setmetatable({}, { __mode = "k" })

local function visit(stand)
	local plot = myPlot()
	if plot and stand.high and not upstairs(plot) then
		if not goUp(plot) then
			return false
		end
	elseif plot and not stand.high and upstairs(plot) then
		goDown(plot)
	end
	return goTo(function()
		return besides(stand)
	end, 1.5, 12)
end

-- what to do with the loot you own: an empty stand, or the worst stand when the loot is clearly better
local function nextPlace(plot)
	local tool = loot()[1]
	if not tool then
		return nil
	end
	-- The best ones stay on the ground floor, where the bot stands guard. What they push out moves upstairs.
	local free, worst = {}, {}
	for _, stand in stands(plot) do
		if (resting[stand.model] or 0) < os.clock() and not stand.model:GetAttribute("RobberyId") then
			local level = stand.high and 2 or 1
			if not stand.full and stand.prompt.ActionText == "Place item" then
				free[level] = free[level] or stand
			elseif stand.full and not stand.safe and stand.prompt.ActionText == "Pick up" and (not worst[level] or stand.rate < worst[level].rate) then
				worst[level] = stand
			end
		end
	end
	if free[1] then
		return tool, free[1]
	end
	for level = 1, 2 do
		if worst[level] and rate(tool) > worst[level].rate * BETTER then
			return tool, worst[level]
		elseif free[2] then
			return tool, free[2]
		end
	end
	return nil
end

local function place(plot)
	local tool, stand = nextPlace(plot)
	if not tool or not goHome(plot) then
		return
	end
	say("placing " .. tool.Name)
	local placed = false
	if visit(stand) then
		local _, humanoid = body()
		if humanoid and stand.full then
			humanoid:UnequipTools()
			hold(stand.prompt)
			waitFor(1.5, function()
				return stand.model:GetAttribute("Occupied") ~= true
			end)
		end
		_, humanoid = body()
		if humanoid and tool.Parent and stand.model:GetAttribute("Occupied") ~= true then
			if tool.Parent ~= me.Character then
				humanoid:EquipTool(tool)
				task.wait(0.3)
			end
			if stand.prompt.ActionText == "Place item" then
				hold(stand.prompt)
			end
			placed = waitFor(1.5, function()
				return stand.model:GetAttribute("Occupied") == true
			end)
		end
	end
	note((placed and "placed " or "could not place ") .. tool.Name .. " on " .. stand.model.Name)
	if not placed then
		resting[stand.model] = os.clock() + 30
	end
end

-- a safe that finished counting down opens by itself once you press Open
local function readySafe(plot)
	for _, stand in stands(plot) do
		if stand.safe and stand.prompt.ActionText == "Open" and stand.prompt.Enabled and (resting[stand.model] or 0) < os.clock() then
			return stand
		end
	end
	return nil
end

local collectAt, collectHigh = 0, false
local function collect(plot)
	collectAt = os.clock() + ROUND
	local list, above, income = {}, {}, 0
	for _, stand in stands(plot) do
		table.insert(stand.high and above or list, stand)
		income += stand.rate
	end
	local waiting = 0
	for _, stand in above do
		waiting += stand.cash
	end
	if waiting > income * 20 and not alarm then -- the climb has to be worth it
		collectHigh = true
	end
	if collectHigh then
		collectHigh = false
		table.move(above, 1, #above, #list + 1, list)
	end
	while running and enabled and on.Collect do
		local root = body()
		local best, bestFar
		for i, stand in list do
			local far = root and flat(stand.pad.Position - root.Position).Magnitude
			far = far and far + (stand.high and 1000 or 0) -- upstairs last, in one go
			if far and (stand.model:GetAttribute("PendingCash") or 0) > math.max(20, stand.rate * 3) and (not best or far < bestFar) then
				best, bestFar = i, far
			end
		end
		if not best or not goHome(plot) then
			return
		end
		say("collecting cash")
		local stand = table.remove(list, best)
		if visit(stand) then
			walk(stand.pad.Position, 1, 0.8, function()
				return (stand.model:GetAttribute("PendingCash") or 0) > stand.rate * 2
			end)
		end
	end
end

local function pending(plot)
	local total = 0
	for _, stand in stands(plot) do
		total += stand.high and stand.cash * 0.05 or stand.cash
	end
	return total
end

------------------------------------------------------------------ spending

local function money()
	return attribute("Cash") or 0
end

local function nextBag()
	local after = 0
	for i, bag in BAGS do
		if attribute("OwnsBag_" .. bag[1]) then
			after = i
		end
	end
	return BAGS[after + 1]
end

local rest = {} -- job -> not before

local function due(job)
	return (rest[job] or 0) < os.clock()
end

local function cashButton(card, price)
	for _, item in card:GetChildren() do
		local label = item:IsA("GuiButton") and item.Visible and item:GetAttribute("PriceKind") == "Cash" and item:FindFirstChild("Name")
		if label and label:IsA("TextLabel") and string.match(label.Text, "^[%d%.]+%a*%$$") then
			return item
		end
	end
	return nil
end

-- walks to a stall, which opens its menu, and taps the cash price on one card until enough() says stop
local function shop(stallName, menuName, cardName, price, enough)
	local stall = middle:FindFirstChild(stallName)
	local menu = child(playerGui, "Workers", menuName)
	local plot = myPlot()
	if not (stall and menu and plot) or not goOut(plot) then
		return
	end
	goTo(function()
		return not menu.Visible and stall.Position or nil
	end, 1.5, 30)
	if waitFor(2, function()
		return menu.Visible
	end) then
		task.wait(0.5)
		local list = menu:FindFirstChild("ScrollingFrame")
		local card = child(list, cardName)
		for _ = 1, 5 do
			local buy = card and cashButton(card)
			if not buy or money() < price or enough() or hunted() or not (running and enabled) then
				break
			end
			local away = buy.AbsolutePosition + buy.AbsoluteSize / 2 - list.AbsolutePosition - list.AbsoluteSize / 2
			list.CanvasPosition += Vector2.new(math.max(away.X, -list.CanvasPosition.X), math.max(away.Y, -list.CanvasPosition.Y))
			task.wait(0.3)
			local spot = buy.AbsolutePosition + buy.AbsoluteSize / 2 - list.AbsolutePosition
			if spot.X > 0 and spot.Y > 0 and spot.X < list.AbsoluteSize.X and spot.Y < list.AbsoluteSize.Y then
				local had = money()
				press(buy)
				waitFor(1.5, function()
					return money() < had - price * 0.5 or enough()
				end)
				task.wait(0.4)
			end
		end
	else
		note(menuName .. " did not open")
	end
	-- step off the stall so the menu closes
	walk(stall.Position + flat(floorOf(plot).Position - stall.Position).Unit * 22, 3, 3)
end

local function buyBag(bag)
	rest.Bag = os.clock() + 60
	say("buying the " .. bag[1] .. " bag")
	local function owned()
		return attribute("OwnsBag_" .. bag[1])
	end
	shop("LootBagTouch", "LootBagShop", "Bag_" .. bag[1], bag[2], owned)
	note(bag[1] .. " bag " .. (owned() and "bought" or "not bought"))
end


local function upper(plot, part) -- is it on the second floor
	return part.Position.Y > floorOf(plot).Position.Y + 8
end

local function lower(plot, part) -- is it in the basement
	return part.Position.Y < floorOf(plot).Position.Y - 6
end

-- your defense pads without a turret, and the turrets you own that stand nowhere
local function defenses(plot)
	local standing, taken, empty, spare = {}, {}, {}, nil
	for _, model in plot:GetChildren() do
		local pad, kind = model:GetAttribute("Pad"), model:GetAttribute("DefenseType")
		if pad and kind then
			taken[pad] = true
			standing[kind] = (standing[kind] or 0) + 1
		end
	end
	local owned = "," .. (attribute("DefenseSlots") or "") .. ","
	for _, pad in plot:GetChildren() do
		local id = pad:GetAttribute("PadId")
		if id and pad:IsA("BasePart") and not taken[id] and string.find(owned, "," .. id .. ",", 1, true)
			and (resting[pad] or 0) < os.clock() and not lower(plot, pad) and (not upper(plot, pad) or bankLadder(plot)) then
			table.insert(empty, pad)
		end
	end
	-- the floor you are on first, to save climbing
	local above = upstairs(plot)
	table.sort(empty, function(a, b)
		local x, y = upper(plot, a) == above, upper(plot, b) == above
		if x ~= y then
			return x
		end
		return a.Position.X < b.Position.X
	end)
	for _, turret in TURRETS do -- the best one wins
		if (attribute("DefenseOwned_" .. turret[1]) or 0) > (standing[turret[1]] or 0) then
			spare = turret[1]
		end
	end
	return empty, spare
end

-- the best turret that costs at most a tenth of your cash each
local function wantTurret(plot)
	local empty, spare = defenses(plot)
	if #empty == 0 or spare then
		return nil
	end
	local best
	for _, turret in TURRETS do
		if turret[2] <= money() * 0.1 then
			best = turret
		end
	end
	return best, #empty
end

local function buyTurrets(turret, count)
	rest.Defend = os.clock() + 60
	say("buying " .. turret[1])
	local name = "DefenseOwned_" .. turret[1]
	local before = attribute(name) or 0
	shop("DefenseTouch", "DefenseShop", "Defense_" .. turret[1], turret[2], function()
		return (attribute(name) or 0) >= before + count
	end)
	note(string.format("%s: bought %d of %d", turret[1], (attribute(name) or 0) - before, count))
end

local function placeTurret(plot, pad, kind)
	local id, select = pad:GetAttribute("PadId"), child(playerGui, "Workers", "DefenseSelect")
	resting[pad] = os.clock() + 45
	if not select or not goHome(plot) then
		return
	end
	say("placing " .. kind)
	if upper(plot, pad) and not upstairs(plot) and not goUp(plot) then
		note("could not get upstairs to place " .. kind)
		return
	elseif not upper(plot, pad) and upstairs(plot) then
		goDown(plot)
	end
	local function placed()
		for _, model in plot:GetChildren() do
			if model:GetAttribute("Pad") == id then
				return true
			end
		end
		return false
	end
	if goTo(function()
		return pad.Position
	end, 2, 15) then
		-- only the PLACE sign: the one over a broken turret asks for Robux
		for try = 1, 3 do
			if select.Visible then
				break
			end
			waitFor(1.5, function()
				return playerGui:FindFirstChild("DefensePlaceBillboard")
			end)
			task.wait(0.4)
			local sign = playerGui:FindFirstChild("DefensePlaceBillboard")
			if not sign or sign.Adornee ~= pad then
				break
			end
			for _, item in sign:GetDescendants() do
				if item:IsA("GuiButton") and item.Visible then
					-- a sign in the world only knows where its button is on the sign, so work out where the sign
					-- is on the screen
					local camera = workspace.CurrentCamera
					local at, seenIt = camera:WorldToScreenPoint(pad.Position + camera.CFrame:VectorToWorldSpace(sign.StudsOffset))
					local nudge = Vector2.new(at.X, at.Y) - sign.AbsoluteSize / 2
					note(string.format("turret sign at %d, %d, on screen: %s, try %d", at.X, at.Y, tostring(seenIt), try))
					press(item, nudge)
					break
				end
			end
			waitFor(1, function()
				return select.Visible
			end)
		end
		if select.Visible then
			task.wait(0.5)
			local card = child(select, "Scrolling", "Slots", "Defense_" .. kind)
			if card and card.Visible then
				press(card)
				waitFor(2, placed)
			end
			local close = select:FindFirstChild("PickerClose")
			if close and select.Visible then
				press(close)
				task.wait(0.4)
			end
		end
	end
	note(kind .. (placed() and " placed on " or " not placed on ") .. id)
end

-- a turret of yours that is shot to pieces and not being repaired yet
local function brokenTurret(plot)
	local best
	for _, model in plot:GetChildren() do
		if model:GetAttribute("DefenseType") and model:GetAttribute("Broken") == true and not model:GetAttribute("RepairAt")
			and (resting[model] or 0) < os.clock() then
			for _, pad in plot:GetChildren() do
				if pad:IsA("BasePart") and pad:GetAttribute("PadId") == model:GetAttribute("Pad") and not lower(plot, pad)
					and (not upper(plot, pad) or bankLadder(plot)) and (not best or (upper(plot, best.pad) and not upper(plot, pad))) then
					best = { model = model, pad = pad }
				end
			end
		end
	end
	return best
end

-- Next to a broken turret the game shows a sign with a Repair button, which starts a timer. After that the same spot
-- says Skip, and that one is not for free, so this taps once and only when it really says Repair.
local function repairTurret(plot, broken)
	local model, pad = broken.model, broken.pad
	resting[model] = os.clock() + 60
	if not goHome(plot) then
		return
	end
	say("repairing the " .. tostring(model:GetAttribute("DefenseType")))
	if upper(plot, pad) and not upstairs(plot) then
		if not goUp(plot) then
			return
		end
	elseif not upper(plot, pad) and upstairs(plot) then
		goDown(plot)
	end
	goTo(function()
		return pad.Position
	end, 6, 12)
	local function button()
		local sign = playerGui:FindFirstChild("DefenseTowerBillboard")
		local item = sign and sign:FindFirstChild("SellButton", true)
		local label = item and item:FindFirstChildOfClass("TextLabel")
		local at = sign and sign.Adornee
		if label and label.Text == "Repair" and at and (at == pad or at:IsDescendantOf(model)) then
			return item, sign, at
		end
		return nil
	end
	waitFor(2, function()
		return button() ~= nil
	end)
	task.wait(0.5) -- it grows into place
	local item, sign, at = button()
	local seen = "no sign"
	if item and model:GetAttribute("Broken") == true and not model:GetAttribute("RepairAt") then
		local camera, spot, visible = workspace.CurrentCamera, nil, false
		for try = 1, 2 do
			spot, visible = camera:WorldToScreenPoint(at.Position + camera.CFrame:VectorToWorldSpace(sign.StudsOffset))
			local size = camera.ViewportSize
			visible = visible and spot.X > 20 and spot.Y > 0 and spot.X < size.X - 20 and spot.Y < size.Y - 40
			local root = body()
			if visible or try == 2 or not root then
				break
			end
			look = flat(pad.Position - root.Position).Unit -- turn the camera to it
			task.wait(0.5)
			look = nil
			task.wait(0.1)
		end
		seen = string.format("sign at %d, %d, on screen: %s", spot.X, spot.Y, tostring(visible))
		if visible then
			press(item, Vector2.new(spot.X, spot.Y) - sign.AbsoluteSize / 2)
			waitFor(2, function()
				return model:GetAttribute("RepairAt") ~= nil or model:GetAttribute("Broken") ~= true
			end)
		end
	end
	local done = model:GetAttribute("RepairAt") ~= nil or model:GetAttribute("Broken") ~= true
	note(string.format("%s on %s: %s (%s)", model:GetAttribute("DefenseType"), tostring(model:GetAttribute("Pad")), done and "repair started" or "not repaired", seen))
	if done then
		resting[model] = os.clock() + 10
	end
end

-- the middle rail of a ladder, and the direction you stand in to get on it
local function railOf(ladder, room)
	local rails, center = {}, Vector3.zero
	for _, part in ladder and ladder:GetChildren() or {} do
		if part:IsA("TrussPart") then
			table.insert(rails, part)
			center += part.Position
		end
	end
	local best
	for _, part in rails do
		if not best or flat(part.Position - center / #rails).Magnitude < flat(best.Position - center / #rails).Magnitude then
			best = part
		end
	end
	if not best then
		return nil
	end
	local ax, az = best.CFrame.LookVector, best.CFrame.RightVector
	local toward = flat(room - best.Position)
	local off = math.abs(toward:Dot(flat(ax))) > math.abs(toward:Dot(flat(az))) and flat(ax) or flat(az)
	off = off.Unit * (toward:Dot(off) > 0 and 1 or -1)
	return best, off
end

local function rail()
	return railOf(vault:FindFirstChild("Ladder"), interior.Position)
end

-- climbs until done() or the height is reached
local function climb(height, seconds, done, part, off)
	if not part then
		part, off = rail()
	end
	if not part then
		return false
	end
	local foot = part.Position + off * 2.2
	local root = body()
	if root and flat(root.Position - foot).Magnitude > 3 then
		goTo(function()
			return foot
		end, 1.3, 8)
	end
	local till = os.clock() + seconds
	while running and enabled and os.clock() < till do
		root = body()
		if not root then
			break
		end
		if root.Position.Y >= height or (done and done()) then
			wish = nil
			return true
		end
		local way = flat(part.Position - root.Position)
		wish = way.Magnitude > 0.3 and way.Unit or -off
		task.wait(0.03)
	end
	wish = nil
	return false
end

-- your second floor has its own ladder
function bankLadder(plot)
	local ladder, floor = plot:FindFirstChild("Floor2Ladder"), floorOf(plot)
	if ladder and floor then
		return railOf(ladder, floor.Position)
	end
	return nil
end

function upstairs(plot)
	local root, part = body(), bankLadder(plot)
	return root ~= nil and part ~= nil and inside(plot) and root.Position.Y > part.Position.Y + part.Size.Y / 2 + 1
end

function goUp(plot)
	local part, off = bankLadder(plot)
	if not part then
		return false
	end
	local top = part.Position.Y + part.Size.Y / 2
	onLadder = true
	local up = climb(top + 1.5, 9, nil, part, off) and walk(part.Position - off * 3, 1.5, 1.5) and upstairs(plot)
	onLadder = false
	return up
end

function goDown(plot)
	local part, off = bankLadder(plot)
	local root = body()
	if part and root then
		say("going downstairs")
		-- around to a side of the hole that has no ladder, then drop in
		local hole, along = part.Position + off * 6, Vector3.new(-off.Z, 0, off.X)
		local side = (root.Position - hole):Dot(along) > 0 and 1 or -1
		for _, turn in { side, -side } do
			if goTo(function()
				return hole + along * turn * 9
			end, 2, 6) or not upstairs(plot) then
				break
			end
		end
		walk(hole, 1.5, 2)
		waitFor(1.5, function()
			return not upstairs(plot)
		end)
	end
end

-- The basement has one ladder out. Nothing down there is worth leaving your base alone for, so the bot only ever
-- ends up in it by accident.
local function inBasement(plot)
	local root, floor = body(), floorOf(plot)
	return root ~= nil and floor ~= nil and lower(plot, root) and flat(root.Position - floor.Position).Magnitude < 90
end

local function leaveBasement(plot)
	local bunker, root = plot:FindFirstChild("NewBunker"), body()
	local floor = bunker and bunker:FindFirstChild("Floor")
	local part, off = railOf(bunker, floor and floor.Position or root.Position)
	if not part then
		return false
	end
	say("climbing out of the basement")
	busy, onLadder = true, true
	goTo(function()
		return part.Position + off * 4
	end, 2, 12)
	local top = part.Position.Y + part.Size.Y / 2
	local out = climb(top + 1.5, 9, nil, part, off) and walk(part.Position - off * 4, 1.5, 1.5)
	busy, onLadder = false, false
	out = out and not inBasement(plot)
	if not out then
		note("could not get out of the basement")
	end
	return out
end

local function bankPad(plot)
	local pads = workspace:FindFirstChild("ExpandPads")
	local model = pads and pads:FindFirstChild(plot.Name)
	local pad = model and model:FindFirstChild("Pad")
	local price = model and model:GetAttribute("Price") or 0
	if pad and model:GetAttribute("Show") and model:GetAttribute("Owner") == me.UserId and price > 0 and not lower(plot, pad)
		and (pad.Position.Y < floorOf(plot).Position.Y + 8 or (bankLadder(plot) and pad.Position.Y < floorOf(plot).Position.Y + 34)) then
		return pad, price
	end
	return nil
end

-- small steps whenever they are cheap next to your cash or the next bag is far away
local function wantBank(plot)
	local pad, price = bankPad(plot)
	if not pad then
		return nil
	end
	local bag = on.Bag and nextBag()
	if bag and price > money() * 0.1 then
		local income = 0
		for _, stand in stands(plot) do
			income += stand.rate
		end
		if money() + income * 600 >= bag[2] then
			return nil -- the next bag is under ten minutes away, save up for it
		end
	end
	if pad and money() >= price and (not bag or price <= money() * 0.3 or bag[2] > price * 20) then
		return pad, price
	end
	return nil
end

local function buyBank(plot, pad, price)
	rest.Bank = os.clock() + 4
	if not goHome(plot) then
		return
	end
	say("upgrading the bank")
	local high = pad.Position.Y > floorOf(plot).Position.Y + 8
	if high and not upstairs(plot) and not goUp(plot) then
		note("could not get upstairs")
		rest.Bank = os.clock() + 60
		return
	end
	local before = money()
	if goTo(function()
		return pad.Parent and pad.Position
	end, 1.5, 15) then
		local done = waitFor(3, function()
			return money() <= before - price * 0.9
		end)
		note(string.format("bank upgrade for %d: %s", price, done and "bought" or "nothing happened"))
		if not done then
			rest.Bank = os.clock() + 60
		end
	end
end

------------------------------------------------------------------ the vault

local HALF = interior.Size / 2
local SIDES = { Back = Vector3.new(1, 0, 0), Left = Vector3.new(0, 0, -1), Right = Vector3.new(0, 0, 1) }

local function half(side)
	local d = SIDES[side]
	return math.abs(d.X) * HALF.X + math.abs(d.Z) * HALF.Z
end

-- The hole is where somebody swung, not in the middle of the wall. The game fills the rest of the wall with small
-- blockers, so the widest gap between them at chest height is the way in.
local function holeAt(side)
	local plates = workspace:FindFirstChild("VaultPlate_Local")
	local plate = plates and plates:FindFirstChild(side)
	if not plate then
		return 0
	end
	local axis = side == "Back" and "Z" or "X"
	local floor, edge = -HALF.Y, HALF[axis] - 1.5
	local solid = {}
	for _, part in plate:GetDescendants() do
		if part.Name == "WallBlocker" and part:IsA("BasePart") and part.CanCollide then
			local at = interior.CFrame:PointToObjectSpace(part.Position)
			if at.Y > floor + 1 and at.Y < floor + 5 then
				local long = math.max(part.Size.X, part.Size.Z) / 2
				table.insert(solid, { at[axis] - long, at[axis] + long })
			end
		end
	end
	if #solid == 0 then
		return 0
	end
	table.sort(solid, function(a, b)
		return a[1] < b[1]
	end)
	table.insert(solid, { edge, edge })
	local from, low, high = -edge, 0, 0
	for _, piece in solid do
		if piece[1] - from > high - low then
			low, high = from, piece[1]
		end
		from = math.max(from, piece[2])
	end
	if high - low < 3 then
		return 0
	end
	-- there is a small ramp in front of the middle, so use the part of the gap closest to it
	return high - low < 5 and (low + high) / 2 or math.clamp(0, low + 2.5, high - 2.5)
end

local function beside(side, far, shift) -- a spot `far` studs outside a wall
	local along = side == "Back" and Vector3.new(0, 0, shift or 0) or Vector3.new(shift or 0, 0, 0)
	local spot = interior.CFrame:PointToWorldSpace(SIDES[side] * (half(side) + far) + along)
	return Vector3.new(spot.X, interior.Position.Y - HALF.Y + 2, spot.Z)
end

local function inVault()
	local root = body()
	local at = root and interior.CFrame:PointToObjectSpace(root.Position)
	return at ~= nil and math.abs(at.X) < HALF.X and math.abs(at.Z) < HALF.Z and math.abs(at.Y) < HALF.Y
end

local function guardRoot()
	local guard = middle:FindFirstChild("sir") or workspace:FindFirstChild("sir", true)
	return guard and guard:FindFirstChild("HumanoidRootPart")
end

-- the guard sees 44 studs, but not through the vault
local function seen(spot)
	local guard = guardRoot()
	if not guard or flat(guard.Position - spot).Magnitude > 47 then
		return false
	end
	local a = interior.CFrame:PointToObjectSpace(guard.Position)
	local b = interior.CFrame:PointToObjectSpace(spot)
	local low, high = 0, 1
	for _, axis in { "X", "Z" } do
		local from, by = a[axis], b[axis] - a[axis]
		if math.abs(by) < 1e-3 then
			if math.abs(from) > HALF[axis] then
				return true
			end
		else
			local t1, t2 = (-HALF[axis] - from) / by, (HALF[axis] - from) / by
			low, high = math.max(low, math.min(t1, t2)), math.min(high, math.max(t1, t2))
		end
	end
	return low > high
end

-- the wall that stays out of his sight the longest: he walks a circle around the vault
local function ladderSide() -- the ladder stands against one wall, so a hole there leads nowhere
	local ladder = vault:FindFirstChild("Ladder")
	local at = ladder and interior.CFrame:PointToObjectSpace(ladder:GetPivot().Position)
	for side, d in SIDES do
		if at and at:Dot(d) > half(side) * 0.6 then
			return side
		end
	end
	return nil
end

local lastGuard, turning = nil, 1
local stubborn -- a wall that just would not break
local function bestSide(from)
	local guard = guardRoot()
	if not guard then
		return ladderSide() == "Back" and "Right" or "Back"
	end
	local at = interior.CFrame:PointToObjectSpace(guard.Position)
	local angle = math.atan2(at.Z, at.X)
	if lastGuard then
		local moved = (angle - lastGuard + math.pi) % (2 * math.pi) - math.pi
		if math.abs(moved) > 0.02 then
			turning = moved > 0 and 1 or -1
		end
	end
	lastGuard = angle
	local travel = flat(interior.Position - from).Magnitude / 40
	local ahead = angle + turning * math.clamp(0.25 * (travel + 2.5), 0, 2.5)
	local best, bestScore
	local blocked = ladderSide()
	for side, d in SIDES do
		if side == blocked or side == stubborn then
			continue
		end
		local score = -Vector3.new(math.cos(ahead), 0, math.sin(ahead)):Dot(d)
		if not best or score > bestScore then
			best, bestScore = side, score
		end
	end
	return best
end

local function kilos(model)
	local label = model:FindFirstChild("Weight", true)
	local text = label and label:IsA("TextLabel") and string.gsub(label.Text, ",", "")
	local n, unit = string.match(text or "", "([%d%.]+)%s*(%a*)")
	return n and tonumber(n) * (string.upper(unit) == "T" and 1000 or 1) or nil
end

-- How fast loot makes you (share of 34) and the guard, by rarity. He starts about 70 studs behind when the roof
-- trick works, so from Legendary up he catches you before you are home and you have to pick the loot up again.
local PACE = { EPIC = { 0.8, 36 }, LEGENDARY = { 0.75, 37 }, MYTHIC = { 0.7, 37 }, SECRET = { 0.65, 38 },
	CELESTIAL = { 0.65, 38 }, INFERNAL = { 0.65, 38 } }

local function canCarryHome(model)
	local plot = myPlot()
	local front = plot and doorway(plot)
	for _, label in model:GetDescendants() do
		local pace = label:IsA("TextLabel") and PACE[string.upper(label.Text)]
		if pace and front then
			local way = flat(front - interior.Position).Magnitude - 10
			return (pace[2] / (34 * pace[1]) - 1) * way < 66
		end
	end
	return true
end

-- loot in the vault that fits in the bag, best first
local function offers(room, least)
	local list, open = {}, false
	for _, model in (workspace:FindFirstChild("VaultLoot_Local") or Instance.new("Folder")):GetChildren() do
		local prompt = model:FindFirstChild("TakeVaultItem", true)
		if prompt then
			open = open or prompt.Enabled
			local kg, rate = kilos(model), model:GetAttribute("Cps") or 0
			if kg and kg <= room and (resting[model] or 0) < os.clock() and rate > least then
				-- loot the guard catches you with takes a few pickups on the way, so it has to be worth more
				local score = canCarryHome(model) and rate or rate * 0.6
				table.insert(list, { model = model, prompt = prompt, kg = kg, rate = rate, score = score, name = prompt.ObjectText, at = prompt.Parent.Position })
			end
		end
	end
	table.sort(list, function(a, b)
		return a.score > b.score
	end)
	return list, open
end

local function bagRoom()
	local character = me.Character
	local bag = character and character:FindFirstChild("LootBag")
	return bag and (bag:GetAttribute("MaxKg") or 0) - (bag:GetAttribute("HeldKg") or 0) or 0
end

-- what new loot has to beat to be worth a trip
local function bar(plot)
	local lowest, income, empty = math.huge, 0, false
	for _, stand in stands(plot) do
		income += stand.rate
		empty = empty or not stand.full
		if stand.full and not stand.safe then
			lowest = math.min(lowest, stand.rate)
		end
	end
	local share = on.Defend and income >= GUARD and WORTH or 0.01
	if empty or lowest == math.huge then
		return income * share
	end
	return math.max(lowest * BETTER, income * share)
end

local vaultRest = 0
local chase
local function carrying()
	return attribute("CarryingStolenItem") == true
end

local function arrested()
	return type(attribute("ArrestT0")) == "number"
end

-- events park their own building on top of the vault for a few minutes
local function vaultGone()
	for _, event in { "KrampusCastle", "SantaFactory" } do
		local nextAt = workspace:GetAttribute(event .. "NextAt")
		local left = type(nextAt) == "number" and nextAt - workspace:GetServerTimeNow() or -1
		if workspace:FindFirstChild(event) or (left > 0 and left < 45) then -- or not enough time to get in and out
			return true
		end
	end
	return false
end

-- from wall to wall on a ring outside the vault, so its corners are never in the way
local function toSide(side, shift)
	local root = body()
	if not root then
		return false
	end
	local goal = interior.CFrame:PointToObjectSpace(beside(side, 4.5, shift))
	for _ = 1, 5 do
		root = body()
		if not root or not (running and enabled) then
			return false
		end
		local at = interior.CFrame:PointToObjectSpace(root.Position)
		if math.abs(at.X) > HALF.X + 30 or math.abs(at.Z) > HALF.Z + 30 then
			break -- far away: the normal path finder handles it
		end
		local a, b = math.atan2(at.Z, at.X), math.atan2(goal.Z, goal.X)
		local turn = (b - a + math.pi) % (2 * math.pi) - math.pi
		if math.abs(turn) < 0.6 then
			break
		end
		local nextAngle = a + math.clamp(turn, -0.8, 0.8)
		local far = 1 / math.max(math.abs(math.cos(nextAngle)) / (HALF.X + 9), math.abs(math.sin(nextAngle)) / (HALF.Z + 9))
		local point = interior.CFrame:PointToWorldSpace(Vector3.new(math.cos(nextAngle) * far, 0, math.sin(nextAngle) * far))
		goTo(function()
			return point
		end, 4, 5)
	end
	return goTo(function()
		return beside(side, 4.5, shift)
	end, shift and 1.2 or 2.5, 30)
end

local function breakIn()
	local started, hits, side, calm, faced = os.clock(), 0, nil, false, nil
	stubborn = nil
	while running and enabled and on.Vault and not hunted() and not vaultGone() and os.clock() - started < 75 do
		task.wait(0.03)
		local root, humanoid, character = body()
		if not root then
			return nil
		end
		local _, open = offers(math.huge, -1)
		if open and hits == 0 and flat(interior.Position - root.Position).Magnitude > 55 then
			say("somebody opened the vault, going there") -- it closes again after a while, so look once more up close
			goTo(function()
				return interior.Position
			end, 50, 20)
			continue
		end
		if open then
			if hits > 0 then
				note(string.format("%s vault open after %d swings", tostring(vault:GetAttribute("WeatherTrait") or "normal"), hits))
			end
			local hole = vault:GetAttribute("OpenSide") -- may be somebody else's
			return SIDES[hole] and hole or side or bestSide(root.Position)
		end
		if not side then
			side, hits = bestSide(root.Position), 0
		end
		if root.Position.Y > interior.Position.Y - HALF.Y + 14 then
			note("something stands on the vault, leaving it alone")
			vaultRest = os.clock() + 120
			return nil
		end
		-- ten are enough for a normal vault; lava and other special ones take longer, but their loot is worth more
		local trait = vault:GetAttribute("WeatherTrait")
		if hits >= (trait and 45 or 16) then
			if stubborn then
				break
			end
			note("the " .. side .. " wall would not break, trying another")
			stubborn, side = side, nil
			continue
		end
		local spot, guard = beside(side, 4.5), guardRoot()
		-- each swing he sees fills a quarter of the meter; it drains by itself when you stop
		local suspicion = tonumber(attribute("GuardSuspicion")) or 0
		calm = suspicion >= 0.5 or (calm and suspicion > 0.2)
		if flat(spot - root.Position).Magnitude > 6 then
			say("sneaking to the vault")
			if not toSide(side) then
				side = nil
			end
		elseif calm or (guard and flat(guard.Position - root.Position).Magnitude < 12) then
			say("waiting for the guard")
			task.wait(0.15)
			if seen(spot) and hits == 0 then
				side = nil
			end
		else
			local hammer = character:FindFirstChild("Hammer") or me.Backpack:FindFirstChild("Hammer")
			if not hammer then
				note("no hammer")
				return nil
			end
			if hammer.Parent ~= character then
				humanoid:EquipTool(hammer)
				task.wait(0.25)
			end
			say("breaking the wall")
			if faced ~= side then -- one small step turns you to the wall; this close the game does not need more
				faced = side
				wish = flat(beside(side, 0) - root.Position).Unit
				task.wait(0.04)
				wish = nil
			end
			hammer:Activate()
			task.wait(0.05)
			hammer:Deactivate()
			hits += 1
			task.wait(0.45)
		end
	end
	if not hunted() then
		note("could not get in after " .. hits .. " swings")
		vaultRest = os.clock() + 60
	end
	return nil
end

local function takeLoot(plot)
	local got = 0
	local least = bar(plot)
	for _ = 1, 6 do
		local list, open = offers(bagRoom(), least)
		local pick = list[1]
		if not (open and pick and running and enabled) then
			break
		end
		say("taking " .. pick.name)
		local held = bagRoom()
		local taken = false
		for try = 1, 2 do
			local near = goTo(function()
				return pick.model.Parent and pick.at
			end, try == 1 and 4.5 or 2.5, try == 1 and 8 or 1.5) or try == 2
			taken = near and pick.prompt.Parent and hold(pick.prompt) and waitFor(1, function()
				return carrying() or bagRoom() < held - 0.5
			end)
			if taken or not pick.prompt.Parent or not pick.prompt.Enabled then
				break
			end
		end
		note((taken and "took " or "missed ") .. pick.name .. " " .. pick.rate .. "/s, " .. pick.kg .. " kg")
		if taken then
			got += 1
			break -- the first one locks the vault, and after that the game refuses every other one
		else
			resting[pick.model] = os.clock() + 20
		end
	end
	return got
end

local function lockdownPart(name)
	local folder = workspace:FindFirstChild("VaultLockdownLocal")
	return folder and folder:FindFirstChild(name, true)
end

local function bombPrompt()
	local prompt = lockdownPart("PlantBomb")
	return prompt and prompt.Enabled and prompt or nil
end

-- The game drops this marker above the roof at the moment the bomb has cut the hole and the ladder has grown
-- through it. Before that the ladder ends under a closed roof.
local function roofOpen()
	return lockdownPart("HoleGuide") ~= nil
end

local function plant(roof)
	say("climbing up to plant the bomb")
	local _, off = rail()
	climb(roof - 8, 8, function()
		local prompt, root = bombPrompt(), body()
		return attribute("VaultLock") ~= "Locked" or (prompt and root and root.Position.Y > interior.Position.Y + HALF.Y * 0.75)
	end)
	for _ = 1, 12 do
		local prompt = bombPrompt()
		if prompt then
			hold(prompt)
		end
		if attribute("VaultLock") ~= "Locked" then
			break
		end
		wish = off and -off -- keep holding on to the ladder
		task.wait(0.15)
	end
	wish = nil
end

local function takeCover()
	local part, off = rail()
	local root, humanoid = body()
	if part and root and root.Position.Y > interior.Position.Y then
		humanoid.Jump = true -- let go of the ladder
	end
	if part and root then
		walk(part.Position + off * 11, 2, 1.5, function()
			return not roofOpen()
		end)
	end
	while running and enabled and inVault() and attribute("VaultLock") == "Planted" and not roofOpen() do
		local boom = attribute("VaultLockBoomT")
		local left = type(boom) == "number" and boom - workspace:GetServerTimeNow() or 0
		say(left > 0 and string.format("bomb in %.0f, then up the ladder", left) or "waiting for the roof to open")
		task.wait(0.1)
	end
end

-- From the top of the ladder to home. The chase starts the moment you are 5 studs outside the vault's walls, even
-- up here, so every step stays inside until the final run.
local function leaveRoof(plot, roof)
	local front = doorway(plot)
	local spot = vault:FindFirstChild("BombSpot")
	if not (front and body()) then
		return
	end
	local function onRoof()
		local at = body()
		return at ~= nil and at.Position.Y > roof - 5
	end
	local function free()
		return onRoof() and carrying() and not arrested()
	end
	local way = flat(front - interior.Position).Unit
	local far = interior.CFrame:PointToObjectSpace(interior.Position - way * 100)
	far *= math.min((HALF.X - 1) / math.abs(far.X), (HALF.Z - 1) / math.abs(far.Z))
	local lure = interior.CFrame:PointToWorldSpace(far)
	if spot then
		-- sideways past the hole first
		local hole = interior.CFrame:PointToObjectSpace(spot.Position)
		local alongX = math.abs(hole.X) > math.abs(hole.Z)
		local side = (alongX and far.Z or far.X) > 0 and 10 or -10
		local past = alongX and Vector3.new(math.sign(hole.X) * (HALF.X - 1), 0, side) or Vector3.new(side, 0, math.sign(hole.Z) * (HALF.Z - 1))
		say("around the hole")
		walk(interior.CFrame:PointToWorldSpace(past), 1.5, 2, free)
	end
	-- While you are up here the guard waits below, always on your side, but he needs about six seconds to get
	-- halfway around. So: lure him to the far side, then sprint across and straight off the edge on the home side.
	say("luring the guard to the far side")
	walk(lure, 1.5, 4, free)
	waitFor(9, function()
		local guard = guardRoot()
		return not enabled or not guard or not free() or flat(guard.Position - interior.Position).Unit:Dot(-way) > 0.98
	end)
	say("running off the roof")
	walk(interior.Position + way * 62, 4, 6)
end

-- picks the next step from what the vault looks like right now, so it also recovers after a fall
-- out of a vault that is not in lockdown: through any hole, and if they have all closed, makes a new one
local outTries = 0
local function breakOut()
	say("leaving through the wall")
	local blocked, root = ladderSide(), body()
	local order = {}
	for side in SIDES do
		if side ~= blocked then
			table.insert(order, side)
		end
	end
	table.sort(order, function(a, b)
		return root ~= nil and flat(beside(a, 0) - root.Position).Magnitude < flat(beside(b, 0) - root.Position).Magnitude
	end)
	for _, side in order do
		local shift = holeAt(side)
		if inVault() and not attribute("VaultLock") and walk(beside(side, -6, shift), 3, 2) then
			walk(beside(side, 8, shift), 3, 2)
		end
	end
	local side = order[outTries % #order + 1] -- another wall when the last one would not break
	if not inVault() or attribute("VaultLock") then
		return
	end
	outTries += 1
	say("walled in, breaking out")
	walk(beside(side, -3), 1.5, 3)
	local _, humanoid = body()
	local hammer = me.Character and me.Character:FindFirstChild("Hammer") or me.Backpack:FindFirstChild("Hammer")
	if not (humanoid and hammer) then
		return
	end
	humanoid:EquipTool(hammer)
	task.wait(0.25)
	-- from inside, a swing only counts when you are pressed right up against the wall
	wish = flat(beside(side, 8) - beside(side, -3)).Unit
	task.wait(0.4)
	for _ = 1, 14 do
		if not (running and enabled and inVault()) or attribute("VaultLock") then
			break
		end
		hammer:Activate()
		task.wait(0.05)
		hammer:Deactivate()
		task.wait(0.45)
	end
	wish = nil
	if attribute("VaultLock") then
		return
	end
	walk(beside(side, 8), 3, 3)
	note(inVault() and "walled in, could not break out" or "broke out of the closed vault")
end

local function escape(plot)
	busy = true
	local started, tries = os.clock(), 0
	local spot = vault:FindFirstChild("BombSpot")
	local roof = spot and spot.Position.Y + 5 or interior.Position.Y + HALF.Y + 5
	while running and enabled and inVault() and os.clock() - started < 75 do
		local stage = attribute("VaultLock")
		if roofOpen() then
			tries += 1
			say("roof is open, climbing out")
			if climb(roof + 2.5, 7, function()
				return not inVault() and (body() and body().Position.Y or 0) < roof - 10
			end) then
				break
			end
			if tries == 3 then
				note("cannot get up the ladder")
			end
			local part, off = rail()
			if part then
				walk(part.Position + off * 8, 2, 1.5) -- step back and try again
			end
		elseif stage == "Locked" then
			plant(roof)
		elseif stage == "Planted" then
			takeCover()
		elseif stage == "Blown" then
			task.wait(0.1) -- the hole shows up a moment later
		else
			breakOut()
		end
		task.wait()
	end
	local root = body()
	if root and root.Position.Y > roof then
		leaveRoof(plot, roof)
	end
end

-- When the guard gets you, the loot falls down next to you and he walks back to the vault. Picking it up again
-- gives you a new head start from there, so even slow loot gets home in a few hops.
local function myDrop()
	local folder = workspace:FindFirstChild("VaultDrops")
	for _, drop in folder and folder:GetChildren() or {} do
		if drop:GetAttribute("DroppedBy") == me.UserId and (resting[drop] or 0) < os.clock() then
			local prompt = drop:FindFirstChildWhichIsA("ProximityPrompt", true)
			if prompt then
				return drop, prompt
			end
		end
	end
	return nil
end

local function spotOf(prompt)
	local parent = prompt.Parent
	if parent and parent:IsA("Attachment") then
		return parent.WorldPosition
	end
	return parent and parent:IsA("BasePart") and parent.Position or nil
end

local function recover(plot)
	local started, hops = os.clock(), 0
	while running and enabled and os.clock() - started < 120 do
		waitFor(4, function()
			return not attribute("CombatStunned") and body() ~= nil
		end)
		if not carrying() then
			-- a caught haul takes a moment to land
			waitFor(hops == 0 and 2.5 or 4, function()
				return myDrop() ~= nil
			end)
			local drop, prompt = myDrop()
			if not drop then
				break
			end
			say("picking the loot up again")
			if not SAFE[prompt.ActionText] then
				note("dropped loot says: " .. prompt.ActionText)
				SAFE[prompt.ActionText] = not string.find(string.lower(prompt.ActionText), "robux") and not string.find(string.lower(prompt.ActionText), "buy") or nil
			end
			local reached = goTo(function()
				return prompt.Parent and spotOf(prompt)
			end, 4, 15)
			if not (reached and hold(prompt) and waitFor(1, carrying)) then
				if drop.Parent and not prompt.Enabled then
					task.wait(0.3)
				elseif drop.Parent then
					resting[drop] = os.clock() + 3
				end
				continue
			end
			hops += 1
		end
		say("running home")
		if goHome(plot, carrying) then
			waitFor(1.5, function()
				return not carrying()
			end)
		end
		if inside(plot) and not carrying() then
			break
		end
	end
	note("picked dropped loot up " .. hops .. " times")
end

local function heist(plot)
	local before = attribute("VaultHauls") or 0
	if not goOut(plot) then
		vaultRest = os.clock() + 10
		return
	end
	for try = 1, 3 do
		local side = breakIn()
		if not side then
			vaultRest = math.max(vaultRest, os.clock() + 5)
			return
		end
		local shift = holeAt(side)
		say("going in")
		if side ~= ladderSide() and toSide(side, shift) then
			walk(beside(side, -7, shift), 2.5, 3)
		end
		local root = body()
		if inVault() or hunted() or not root then
			break
		end
		local at = interior.CFrame:PointToObjectSpace(root.Position)
		note(string.format("try %d: missed the hole at %.0f in the %s wall, I am at %.0f, %.0f", try, shift, side, at.X, at.Z))
		task.wait(0.5)
	end
	if not inVault() then
		if not hunted() then
			note("no way into the vault")
			vaultRest = os.clock() + 30
		end
		return
	end
	busy = true
	local got = takeLoot(plot)
	if got == 0 and not carrying() then
		vaultRest = os.clock() + 45
		escape(plot)
		busy = false
		return
	end
	escape(plot)
	if carrying() then
		say("running home")
		goHome(plot, carrying)
		waitFor(1.5, function()
			return not carrying()
		end)
	end
	busy = false
	if (attribute("VaultHauls") or 0) == before then
		recover(plot)
	end
	local won = (attribute("VaultHauls") or 0) > before
	note(won and "heist done" or "heist failed, stage: " .. main.Text)
	vaultRest = os.clock() + (won and 1 or 8)
end

local function wantVault(plot)
	if vaultRest > os.clock() or vaultGone() or carrying() or arrested() or bagRoom() <= 0 then
		return false
	end
	local folder = workspace:FindFirstChild("VaultLoot_Local")
	if not folder or #folder:GetChildren() == 0 then
		return false
	end
	return #(offers(bagRoom(), bar(plot))) > 0
end

------------------------------------------------------------------ castle and factory

-- Krampus's Castle and Santa's Factory stand on the vault for five minutes, full of loot nobody can steal from you
-- later. Krampus sits on his throne and needs a moment to get up, Santa walks around. In: your own ladder against the lowest roof, the hammer, and drop through the hole. Out: a bomb on the door.
local EVENTS = {
	KrampusCastle = { items = "KrampusCastleItems_Local", take = "TakeCastleItem", rise = 1.2 },
	SantaFactory = { items = "SantaFactoryBelt_Local", take = "TakeBeltItem", rise = 0, sight = 18 },
}
local UNITS = { K = 1e3, M = 1e6, B = 1e9, T = 1e12 }
local raidRest, raids = 0, 0
local rays = RaycastParams.new() -- only sees the event building
rays.FilterType = Enum.RaycastFilterType.Include
pcall(function()
	rays.RespectCanCollide = true
end)

local function event()
	for name, info in EVENTS do
		local model = workspace:FindFirstChild(name)
		if model and model:FindFirstChild("FX") then
			local till = workspace:GetAttribute(name .. "Until")
			return model, info, type(till) == "number" and till - workspace:GetServerTimeNow() or 0
		end
	end
	return nil
end

local function eventDoor(model)
	local parts = model:FindFirstChild("Collision")
	return parts and parts:FindFirstChild("ShutterDoor")
end

local function inEvent(model)
	local root, door = body(), eventDoor(model)
	if not (root and door) then
		return false
	end
	local fx = model.FX.CFrame
	local at, gate = fx:PointToObjectSpace(root.Position), fx:PointToObjectSpace(door.Position)
	if at.Z > gate.Z - 0.5 or at.Y < -3 then
		return false
	end
	rays.FilterDescendantsInstances = { model }
	return workspace:Raycast(root.Position + Vector3.new(0, 1, 0), fx:VectorToWorldSpace(Vector3.new(90, 0, 0)), rays) ~= nil
		and workspace:Raycast(root.Position + Vector3.new(0, 1, 0), fx:VectorToWorldSpace(Vector3.new(-90, 0, 0)), rays) ~= nil
		and workspace:Raycast(root.Position + Vector3.new(0, 1, 0), fx:VectorToWorldSpace(Vector3.new(0, 0, -90)), rays) ~= nil
end

local function eventLoot(info, room, least, all)
	local list, folder = {}, workspace:FindFirstChild(info.items)
	for _, prompt in folder and folder:GetDescendants() or {} do
		if prompt.Name == info.take and prompt:IsA("ProximityPrompt") and prompt.Parent:IsA("BasePart") then
			local model = prompt.Parent.Parent
			local kg, earns = kilos(model), 0
			for _, label in model:GetDescendants() do
				if label:IsA("TextLabel") then
					local n, unit = string.match(string.gsub(label.Text, ",", ""), "^%$([%d%.]+)(%a?)/s")
					if n then
						earns = tonumber(n) * (UNITS[string.upper(unit)] or 1)
					end
				end
			end
			if kg and kg <= room and earns > least and (all or (resting[model] or 0) < os.clock()) then
				table.insert(list, { model = model, prompt = prompt, kg = kg, rate = earns, name = prompt.ObjectText })
			end
		end
	end
	table.sort(list, function(a, b)
		return a.rate > b.rate
	end)
	return list
end

local function myLadder(character)
	return character:FindFirstChild("Ladder") or me.Backpack:FindFirstChild("Ladder")
end

local function wantRaid(plot)
	local model, info, left = event()
	if not model or left < 75 or raidRest > os.clock() or not on.Vault or carrying() or arrested() or not myLadder(me.Character) then
		return false
	end
	return eventLoot(info, bagRoom(), bar(plot))[1] ~= nil
end

local function placedLadder() -- yours, once it has fallen into place
	local folder = workspace:FindFirstChild("PlacedLadders")
	for _, ladder in folder and folder:GetChildren() or {} do
		if ladder:GetAttribute("Owner") == me.UserId and typeof(ladder:GetAttribute("BaseCF")) == "CFrame" then
			return ladder, ladder:GetAttribute("PosedFinal") == true and not ladder:GetAttribute("Fell")
		end
	end
	return nil, false
end

local function face(way) -- turns you around with the tiniest step
	wish = way.Unit * 0.12
	task.wait(0.25)
	wish = nil
	task.wait(0.05)
end

-- the lowest roof and the ground next to it that is out in the open, closest to you
local function wayUp(model)
	local root, roof = body(), nil
	for _, part in model:GetDescendants() do
		if part.Name == "RoofCenter" and part:IsA("BasePart") and (not roof or part.Position.Y < roof.Position.Y) then
			roof = part
		end
	end
	if not (root and roof) then
		return nil
	end
	rays.FilterDescendantsInstances = { model }
	local base = model.FX.Position.Y
	local best, bestWay, bestFar
	local top = roof.Position.Y - 3
	for _, way in { roof.CFrame.RightVector, -roof.CFrame.RightVector, roof.CFrame.LookVector, -roof.CFrame.LookVector } do
		local out = flat(way).Unit
		local along = Vector3.new(-out.Z, 0, out.X)
		local alongX = math.abs(roof.CFrame.RightVector:Dot(way)) > 0.5
		local size, wide = alongX and roof.Size.X or roof.Size.Z, alongX and roof.Size.Z or roof.Size.X
		for shift = -0.4, 0.4, 0.05 do
			local spot = roof.Position + out * (size / 2 + 13) + along * (wide * shift)
			local low = Vector3.new(spot.X, base + 3, spot.Z)
			local wall = workspace:Raycast(low, -out * 16, rays)
			if wall and not workspace:Raycast(low, Vector3.new(0, 150, 0), rays) then
				-- The ladder is 5 wide and only stretches to the roof when the wall behind all of it is flat. Next to a
				-- pillar it stays 30 long and ends below the roof, so keep room on both sides too.
				local uneven = 0
				for height = low.Y + 4, top, 4 do
					for _, edge in { -4, -2, 0, 2, 4 } do
						local hit = workspace:Raycast(Vector3.new(low.X, height, low.Z) + along * edge, -out * 20, rays)
						uneven = math.max(uneven, hit and math.abs(hit.Distance - wall.Distance) or 20)
					end
				end
				-- and no raised edge above it that keeps you from stepping onto the roof
				local over = roof.Position.Y + roof.Size.Y / 2 + 1.4
				for _, edge in { -2, 0, 2 } do
					if workspace:Raycast(Vector3.new(low.X, over, low.Z) + along * edge, -out * 16, rays) then
						uneven = math.max(uneven, 15)
					end
				end
				local far = flat(low - root.Position).Magnitude + (uneven > 1 and 500 + uneven * 10 or 0)
				if not best or far < bestFar then
					best, bestWay, bestFar = wall.Position + out * 5, -out, far
				end
			end
		end
	end
	return roof, best, bestWay
end

local function climbIn(model)
	local roof, foot, way = wayUp(model)
	if not foot then
		note("no open side next to the low roof")
		return false
	end
	say("going to the " .. model.Name)
	if not goTo(function()
		return foot
	end, 1.5, 40, function()
		return model.Parent ~= nil
	end) then
		return false
	end
	local root, humanoid, character = body()
	local ladder = root and myLadder(character)
	if not ladder then
		return false
	end
	local top = roof.Position.Y + roof.Size.Y / 2
	for try = 1, 5 do
		local short = false
		say("putting the ladder up")
		root, humanoid = body()
		if not root then
			return false
		end
		humanoid:EquipTool(ladder)
		task.wait(0.35)
		face(way)
		ladder:Activate()
		task.wait(0.1)
		root = body()
		local ledge = root ~= nil and root.Position.Y > foot.Y + 12
		if root and not ledge then -- out from under it
			walk(root.Position - way * 5, 1, 0.6)
		end
		-- It takes a moment to fall against the wall. Walking on before that puts you behind it, where you cannot climb.
		local up = waitFor(4, function()
			return select(2, placedLadder())
		end)
		humanoid:UnequipTools()
		local till = os.clock() + (up and 14 or 0)
		local placed = placedLadder()
		local length = up and placed and placed:GetAttribute("Length")
		if length and not ledge and placed:GetAttribute("BaseCF").Position.Y + length < top - 2 then
			note(string.format("the ladder is only %.0f long here, moving over", length))
			short = true
			till = 0
		end
		local lined = 0
		while running and enabled and os.clock() < till and lined < 4 do
			lined += 1
			local mine = placedLadder()
			root = body()
			if not (root and mine) or root.Position.Y > top + 1.5 then
				break
			end
			local base = mine:GetAttribute("BaseCF")
			local front = base.Position - flat(base.XVector).Unit * 3.2
			say("climbing to the roof")
			if root.Position.Y < front.Y + 8 then
				look, wish = nil, nil
				-- around it when you ended up between the ladder and the wall
				if flat(root.Position - base.Position):Dot(way) > -0.5 then
					local along = Vector3.new(-way.Z, 0, way.X)
					local off = (root.Position - base.Position):Dot(along)
					local aside = along * (off < 0 and -6 or 6)
					local sideways = base.Position + aside + way * flat(root.Position - base.Position):Dot(way)
					walk(sideways, 1, 1.5) -- along the wall first, then out and around
					walk(front + aside, 1.5, 1.5)
				end
				walk(front, 0.8, 2)
			end
			look = way
			local from, since = root.Position.Y, os.clock()
			while running and enabled and os.clock() < till do
				root = body()
				-- at the top the game lifts you over the edge by itself, so keep going until you stand on the roof
				if not root or (root.Position.Y > top + 1.5 and flat(root.Position - foot):Dot(way) > 5.5) then
					break
				end
				if root.Position.Y > from + 1 then
					from, since = root.Position.Y, os.clock()
				elseif os.clock() - since > 1.5 then
					break -- not climbing, line up again
				end
				wish = way
				task.wait(0.03)
			end
			look, wish = nil, nil
			task.wait(0.1)
			root = body()
			if root and not ledge and root.Position.Y > foot.Y + 12 and root.Position.Y < top + 1.5 then
				break -- standing on a ledge: the next ladder goes up from here
			end
		end
		look, wish = nil, nil
		task.wait(0.5)
		root, humanoid, character = body()
		if root and root.Position.Y > top + 1.5 then
			break
		end
		note(string.format("ladder try %d: %s, got to height %.0f of %.0f", try, up and "it stood" or "it was not placed", root and root.Position.Y or 0, top))
		if try == 5 or not root then
			return false
		end
		if root.Position.Y < foot.Y + 12 then
			-- back off the wall first, the old ladder may be in between
			local spot = foot
			if short then
				local along = Vector3.new(-way.Z, 0, way.X)
				local outward = (foot - roof.Position):Dot(along) < 0 and -4 or 4 -- pillars are mostly in the middle
				spot += along * (try % 2 == 1 and outward or -outward)
			end
			walk(root.Position - way * 7, 1.5, 1.5)
			walk(spot - way * 4, 1.5, 3)
			walk(spot, 1, 2)
		end
	end
	-- the hammer hits the roof 14 studs in front of you
	local hammer = character:FindFirstChild("Hammer") or me.Backpack:FindFirstChild("Hammer")
	if not hammer then
		return false
	end
	humanoid:EquipTool(hammer)
	task.wait(0.25)
	local swings = 0
	for _ = 1, 20 do
		root = body()
		if not root or root.Position.Y < top then
			break -- fell in already
		end
		local inward = flat(roof.Position - root.Position)
		if inward.Magnitude > 2 then
			way = inward.Unit
		end
		say("breaking the roof")
		face(way)
		hammer:Activate()
		task.wait(0.05)
		hammer:Deactivate()
		swings += 1
		task.wait(0.35)
		root = body()
		rays.FilterDescendantsInstances = { model }
		local over = root and Vector3.new(root.Position.X, top + 3, root.Position.Z)
		for ahead = 5, 14, 3 do
			if over and not workspace:Raycast(over + way * ahead, Vector3.new(0, -7, 0), rays) then
				walk(root.Position + way * (ahead + 1), 1, 1.5, function()
					local now = body()
					return now and now.Position.Y > top - 1
				end)
				break
			end
		end
	end
	task.wait(0.6)
	note(string.format("%s: %s after %d swings", model.Name, inEvent(model) and "got in" or "did not get in", swings))
	return inEvent(model)
end

local function doorTimes(model) -- seconds until the bomb goes off, seconds until the door shuts again
	local now = workspace:GetServerTimeNow()
	local boom, shut = model:GetAttribute("DoorBoomT"), model:GetAttribute("DoorOpenUntil")
	return type(boom) == "number" and boom - now or -99, type(shut) == "number" and shut - now or -99
end

local function doorPrompt(model)
	local folder = workspace:FindFirstChild(model.Name .. "Door_Local")
	local prompt = folder and folder:FindFirstChild("PlantDoorBomb", true)
	return prompt and prompt:IsA("ProximityPrompt") and prompt or nil
end

local function plantDoor(model)
	local door = eventDoor(model)
	local out = flat(model.FX.CFrame.ZVector).Unit
	say("bomb on the door first")
	goTo(function()
		return door.Position - out * 6
	end, 2.5, 8)
	local prompt = doorPrompt(model)
	if not (prompt and prompt.Enabled) then
		task.wait(0.2)
		return false
	end
	hold(prompt)
	return waitFor(1, function()
		return doorTimes(model) > 0
	end)
end

-- He runs 29.6, you run about 25 with heavy loot, so he must not be close when you grab it.
-- You want to be through the door before he can cut you off anywhere on the way there. Santa only comes after you when
-- he sees you: 18 studs, 30 degrees to either side.
local function beatsGuard(from, door, out, rise, sight)
	local guard = guardRoot()
	if not guard then
		return true
	end
	local to = door.Position + out * 10
	for i = 1, 6 do
		local spot = from + (to - from) * (i / 6)
		local toward = flat(spot - guard.Position)
		local ahead = flat(guard.CFrame.LookVector)
		local unseen = sight and (toward.Magnitude > sight + 8 or (toward.Magnitude > 12 and ahead.Magnitude > 0.1 and ahead.Unit:Dot(toward.Unit) < 0.2))
		if not unseen and flat(guard.Position - spot).Magnitude / 29.6 + rise < flat(spot - from).Magnitude / 23 + 0.25 then
			return false
		end
	end
	return true
end

local function takeEventLoot(plot, model, info)
	local patience -- take the chance after this long
	local belt = info.take == "TakeBeltItem"
	local till, lastSeen = os.clock() + (belt and 150 or 55), os.clock()
	local door, out = eventDoor(model), flat(model.FX.CFrame.ZVector).Unit
	while running and enabled and os.clock() < till and not carrying() and not arrested() do
		task.wait(0.05)
		local _, _, left = event()
		if not left or left < 25 then
			break
		end
		local item = eventLoot(info, bagRoom(), bar(plot))[1]
		if not item then
			if #eventLoot(info, bagRoom(), bar(plot), true) > 0 then
				lastSeen = os.clock()
			elseif os.clock() - lastSeen > (belt and 14 or 1) then
				break -- in the belt's tunnel it does not exist for a few seconds
			end
			task.wait(0.3)
			continue
		end
		lastSeen = os.clock()
		say("taking " .. item.name)
		local function at()
			return item.prompt.Parent and item.prompt.Parent.Position
		end
		-- belts move, so wait until it is on this floor and in the building
		local root = body()
		if not root then
			break
		end
		if not item.prompt.Enabled or not at() then
			task.wait(0.2)
			continue
		end
		if belt then
			-- One lap takes 40 seconds over two floors. Stand on the floor in front of the long stretch downstairs, light
			-- the bomb when it is a few seconds away, and take it as it comes past: 30 straight studs to the door.
			local boom, shut = doorTimes(model)
			local spot = model.FX.CFrame:PointToObjectSpace(at())
			local eta = 99 -- seconds until it is in reach
			if spot.Y < 8 and spot.X < -28 and spot.Z < -12 then
				eta = (60.3 + spot.Z) / 5
			elseif spot.Y < 8 and spot.Z < -30 and spot.X < -9 then
				eta = ((spot.Z > -35 and -11.2 - spot.X + 7.1) or -9 - spot.X) / 5
			elseif spot.Y < 8 and spot.Z < -30 and spot.X < 0 then
				eta = 0
			end
			local trip = item.prompt.HoldDuration + 1.6
			if eta < 6.4 and eta > 2.5 and boom < 0 and shut < eta + trip then
				plantDoor(model)
				continue
			end
			local stand = model.FX.CFrame:PointToWorldSpace(Vector3.new(-4, 0, -33.2))
			if flat(stand - root.Position).Magnitude > 1.4 or math.abs(root.Position.Y - at().Y) > 6 and eta == 0 then
				goTo(function()
					return stand
				end, 0.9, 6)
			end
			if eta > 0 or math.max(shut, boom + 8) < trip or (root.Position - at()).Magnitude > 7.2 then
				say("waiting for " .. item.name .. " to come around")
				task.wait(0.05)
				continue
			end
		end
		if not belt and (root.Position - at()).Magnitude > 6.5 then
			goTo(at, 4.5, 6, function()
				local now = body()
				return item.prompt.Parent ~= nil and item.prompt.Enabled and now ~= nil and (now.Position - item.prompt.Parent.Position).Magnitude > 5.5
			end)
		end
		root = body()
		if root and at() and item.prompt.Enabled and (root.Position - at()).Magnitude < 7.5 then
			local boom, shut = doorTimes(model)
			if not belt and shut < 4.5 and boom < 0 then
				plantDoor(model)
				continue
			end
			local guard = guardRoot()
			local near = guard and flat(guard.Position - root.Position).Magnitude or 99
			local trip = flat(door.Position - root.Position).Magnitude / 23
			local early = boom > math.min(1.2, item.prompt.HoldDuration + trip - 0.2)
			patience = patience or os.clock() + (belt and 95 or 22) -- the belt brings it around again every 40 seconds
			if early or (not beatsGuard(root.Position, door, out, info.rise, info.sight) and os.clock() < patience) then
				say(early and "ready to grab it" or "waiting until he walks off")
				if near < 9 and not belt then
					walk(root.Position + flat(root.Position - guard.Position).Unit * 8, 2, 0.5)
				end
				task.wait(0.05)
				continue
			end
			task.spawn(hold, item.prompt, carrying)
			local held = os.clock() + item.prompt.HoldDuration + 0.5
			while os.clock() < held and not carrying() and at() and body() do -- keep walking along with it
				local way = flat(at() - body().Position)
				wish = not belt and way.Magnitude > 3 and way.Unit or nil -- it stays in reach long enough, and the belt is a trap
				task.wait(0.03)
			end
			wish = nil
			if waitFor(0.6, carrying) then
				note(string.format("took %s $%.0f/s, %.0f kg from the %s", item.name, item.rate, item.kg, model.Name))
				return true
			end
			note("could not grab " .. item.name)
			resting[item.model] = os.clock() + 1
		else
			resting[item.model] = os.clock() + 0.5
		end
		task.wait(0.05)
	end
	return carrying()
end

local function leaveEvent(model)
	local door = eventDoor(model)
	if not door then
		return
	end
	local out = flat(model.FX.CFrame.ZVector).Unit
	local started = os.clock()
	while running and enabled and model.Parent and inEvent(model) and os.clock() - started < 45 do
		local now = workspace:GetServerTimeNow()
		local boom, openTill = model:GetAttribute("DoorBoomT"), model:GetAttribute("DoorOpenUntil")
		local lit = model:GetAttribute("DoorBombT")
		if type(boom) == "number" and type(openTill) == "number" and now >= boom and now < openTill then
			say("door is open, out")
			goTo(function()
				return door.Position - out * 5
			end, 3, 4)
			walk(door.Position + out * 14, 3, 3)
		elseif type(lit) == "number" and type(boom) == "number" and now < boom and boom - now < 6 then
			say("bomb on the door")
			walk(door.Position - out * 13, 2, 1)
			task.wait(0.1)
		else
			say("going to the door")
			goTo(function()
				return door.Position - out * 5
			end, 3, 15)
			local prompt = doorPrompt(model)
			if prompt and prompt.Enabled then
				hold(prompt)
			end
			task.wait(0.4)
		end
	end
end

local function raid(plot)
	local model, info = event()
	if not model or not goOut(plot) then
		raidRest = os.clock() + 10
		return
	end
	local before = attribute("VaultHauls") or 0
	raids += 1
	raidRest = os.clock() + (raids % 3 == 0 and 90 or 15)
	if not inEvent(model) and not climbIn(model) then
		return
	end
	busy = true
	local got = takeEventLoot(plot, model, info)
	leaveEvent(model)
	if carrying() then
		say("running home")
		goHome(plot, carrying)
		waitFor(1.5, function()
			return not carrying()
		end)
	end
	busy = false
	if got and not inside(plot) or myDrop() then
		recover(plot)
	end
	note("raid over, hauls " .. before .. " -> " .. tostring(attribute("VaultHauls") or 0))
	raidRest = os.clock() + 2
end

------------------------------------------------------------------ thieves

local mine = {} -- item id -> income, every item that stood in your bank
local giveUp = {} -- player -> not before

local function myLootOn(player)
	local character = player.Character
	local bag = character and character:FindFirstChild("StolenLoot", true)
	if bag then
		for _, value in bag:GetAttributes() do
			if type(value) == "string" and mine[value] then
				return mine[value]
			end
		end
	end
	return nil
end

local function partOf(player)
	local character = player and player.Character
	return character and character:FindFirstChild("HumanoidRootPart")
end

local friends = {} -- player -> is a friend
local function friend(player)
	if friends[player] == nil then
		local ok, yes = pcall(me.IsFriendsWith, me, player.UserId)
		friends[player] = ok and yes == true
	end
	return friends[player]
end

-- Somebody who carries your loot comes first, then somebody who is taking something, the dearest first. People who
-- only wander around in your bank matter when they are near your best item, so nobody can lure you away from it.
local function lookForThief()
	local plot = myPlot()
	if not plot then
		return nil
	end
	local robbed, best, bestRate = {}, nil, 0
	for _, stand in plot:GetChildren() do
		local id, pad = stand:GetAttribute("ItemId"), stand:FindFirstChild("CollectPad")
		if type(id) == "string" and id ~= "" and stand:GetAttribute("Occupied") and pad then
			local earns = rate(stand)
			mine[id] = math.max(mine[id] or 0, earns)
			if earns >= bestRate then
				best, bestRate = pad.Position, earns
			end
			if stand:GetAttribute("RobberyId") then
				table.insert(robbed, { at = pad.Position, rate = earns })
			end
		end
	end
	local found, score, risk = nil, 0, 0
	for _, player in Players:GetPlayers() do
		local part = player ~= me and partOf(player)
		if part then
			local worth, points = 0, 0
			local loot = myLootOn(player)
			if loot then
				worth, points = loot, 3e15 + loot
			else
				for _, theft in robbed do -- caught in the act
					if (part.Position - theft.at).Magnitude < 12 and 2e15 + theft.rate > points then
						worth, points = theft.rate, 2e15 + theft.rate
					end
				end
				-- your doors are locked, so whoever is inside broke in
				if points == 0 and best and (giveUp[player] or 0) < os.clock() and inside(plot, part) and not friend(player) then
					local far = (part.Position - best).Magnitude
					if far < (player == alarm and 50 or 40) then
						worth, points = bestRate * 0.3, 1e15 - far * 1e12 + (player == alarm and 1e13 or 0)
					end
				end
			end
			if points > score then
				found, score, risk = player, points, worth
			end
		end
	end
	return found, risk
end

local function toolNamed(name)
	return me.Character and me.Character:FindFirstChild(name) or me.Backpack:FindFirstChild(name)
end

local function wield(name)
	local tool, _, humanoid = toolNamed(name), body()
	if tool and humanoid and tool.Parent ~= me.Character then
		humanoid:EquipTool(tool)
	end
	return tool
end

chase = function()
	chasing = true
	local thief, started, swungAt = alarm, os.clock(), 0
	local swings, had = 0, myLootOn(thief)
	while running and enabled and on.Defend and alarm == thief and os.clock() - started < (had and 120 or 15) do
		local root, part = body(), partOf(thief)
		if not (root and part) then
			break
		end
		if attribute("CombatStunned") then
			wish = nil
			task.wait(0.1)
			continue
		end
		task.wait(0.03)
		had = had or myLootOn(thief)
		local plot = myPlot()
		if plot and inBasement(plot) and not lower(plot, part) then
			leaveBasement(plot)
			continue
		end
		if plot and lower(plot, part) and not inBasement(plot) and flat(part.Position - root.Position).Magnitude < 90 then
			if not had then
				break -- there is nothing of yours down there
			end
			say("following a thief into the basement")
			goTo(function()
				local now = partOf(thief)
				return now and now.Position
			end, 3, 3, function()
				return alarm == thief and not inBasement(plot)
			end)
			continue
		end
		if plot and inside(plot, part) and inside(plot) and math.abs(part.Position.Y - root.Position.Y) > 12 then
			say("following a thief to the other floor")
			if part.Position.Y > root.Position.Y then
				goUp(plot)
			else
				goDown(plot)
			end
			continue
		end
		local far = (part.Position - root.Position).Magnitude
		if flat(part.Position - root.Position).Magnitude > 13 then
			say("chasing a thief")
			wield(toolNamed("Speed Coil") and "Speed Coil" or "Bat")
			goTo(function()
				local now = partOf(thief)
				return now and now.Position + flat(now.AssemblyLinearVelocity) * 0.25
			end, 11, 1.5, function()
				return alarm == thief
			end)
		else
			say("batting a thief")
			local bat = wield("Bat")
			wish = flat(part.Position - root.Position).Magnitude > 2 and flat(part.Position - root.Position).Unit or nil
			if bat and far < 6.5 and os.clock() - swungAt > 1.05 then
				swungAt = os.clock()
				swings += 1
				bat:Activate()
				task.wait(0.05)
				bat:Deactivate()
			end
			task.wait(0.05)
		end
	end
	wish, chasing = nil, false
	if alarm == thief then
		giveUp[thief], alarm = os.clock() + 8, nil
	end
	note(string.format("chased a thief for %.0f s, %d swings, %s", os.clock() - started, swings,
		not had and "scared off before they took it" or myLootOn(thief) and "got away" or "no longer has it"))
end

------------------------------------------------------------------ what next

-- waits next to your best stand, so nobody gets far with it
local function guard(plot)
	local best
	for _, stand in stands(plot) do
		if stand.full and not stand.high and (not best or stand.rate > best.rate) then
			best = stand
		end
	end
	local root = body()
	if not (best and root) then
		return
	end
	if not inside(plot) or flat(root.Position - best.pad.Position).Magnitude > 14 then
		say("going back to guard")
		if goHome(plot) then
			visit(best)
		end
	end
	say("guarding your base")
end

-- somebody hangs around your best item: leaving now is asking for it
local function watched(plot)
	local best
	for _, stand in stands(plot) do
		if stand.full and (not best or stand.rate > best.rate) then
			best = stand
		end
	end
	for _, player in Players:GetPlayers() do
		local part = player ~= me and partOf(player)
		if best and part and not friend(player) and (part.Position - best.at).Magnitude < 55 then
			return true, best.rate
		end
	end
	return false, best and best.rate or 0
end

local function think()
	busy, chasing, onLadder, stake = false, false, false, 0
	local plot = myPlot()
	local root = body()
	if not (plot and root) then
		say("waiting")
		return
	end
	if attribute("CombatStunned") then
		return
	end
	if attribute("TutorialActive") == true then
		say("finish the tutorial first")
		return
	end
	if inBasement(plot) then
		leaveBasement(plot)
		return
	end
	local built = event()
	if built and inEvent(built) then -- never stay in there when it goes away
		local _, info = event()
		if on.Vault and not carrying() and not arrested() and wantRaid(plot) then
			takeEventLoot(plot, built, info)
		end
		leaveEvent(built)
		task.wait(0.1)
		return
	end
	if carrying() then -- you took something yourself, or a heist was cut short
		if built then
			say("running home")
		elseif inVault() or root.Position.Y > interior.Position.Y + HALF.Y then
			escape(plot)
		end
		say("running home")
		goHome(plot, carrying)
		if not inside(plot) then
			recover(plot)
		end
		return
	end
	if on.Vault and myDrop() and not attribute("CombatStunned") then
		recover(plot)
		return
	end
	local _, open = offers(math.huge, -1)
	if not built and inVault() and (attribute("VaultLock") or not open or not (on.Vault and wantVault(plot))) then
		escape(plot) -- never hang around in there
		return
	end
	if hunted() then
		chase()
		return
	end
	local empty, spare = defenses(plot)
	local broken = on.Defend and brokenTurret(plot)
	if upstairs(plot) and not (on.Defend and spare and empty[1]) and not (broken and upper(plot, broken.pad)) then
		local pad = on.Bank and (rest.Bank or 0) < os.clock() + 5 and wantBank(plot)
		if not pad or pad.Position.Y < floorOf(plot).Position.Y + 8 then
			goDown(plot)
			return
		elseif not due("Bank") then
			say("waiting for the next upgrade")
			return -- the next one is up here too
		end
	end
	if on.Place and nextPlace(plot) then
		place(plot)
		return
	end
	if broken and not alarm then
		repairTurret(plot, broken)
		return
	end
	local safe = on.Place and readySafe(plot)
	if safe and goHome(plot) then
		say("opening a safe")
		if visit(safe) then
			hold(safe.prompt)
		end
		resting[safe.model] = os.clock() + 15
		return
	end
	local bag = on.Bag and nextBag()
	local owed = pending(plot)
	if on.Collect and owed > 50 and (collectAt < os.clock() or (bag and money() < bag[2] and money() + owed >= bag[2])) then
		collect(plot)
		return
	end
	if bag and due("Bag") and money() >= bag[2] then
		buyBag(bag)
		return
	end
	if on.Bank and due("Bank") then
		local pad, price = wantBank(plot)
		if pad then
			buyBank(plot, pad, price)
			return
		end
	end
	if on.Defend then
		local empty, spare = defenses(plot)
		if empty[1] and spare then
			placeTurret(plot, empty[1], spare)
			return
		end
		local turret, count = wantTurret(plot)
		if turret and due("Defend") then
			buyTurrets(turret, count)
			return
		end
	end
	local danger, best = false, 0
	if on.Defend then
		danger, best = watched(plot)
	end
	if wantRaid(plot) then
		local _, info = event()
		local prize = eventLoot(info, bagRoom(), bar(plot))[1]
		if prize and (not danger or prize.rate > best * 0.5) then
			stake = prize.rate
			raid(plot)
			return
		end
	end
	if on.Vault and wantVault(plot) then
		local prize = offers(bagRoom(), bar(plot))[1]
		if prize and (not danger or prize.rate > best * 0.5) then
			stake = prize.rate
			heist(plot)
			return
		end
	end
	if on.Defend then
		guard(plot)
		return
	end
	say(on.Vault and "nothing worth taking, waiting for restock" or "waiting for cash")
end

------------------------------------------------------------------ buttons

main = button(VERSION .. ": on", 34, 218, function()
	enabled = not enabled
	wish = nil
	main.TextColor3 = enabled and GREEN or GRAY
	say(enabled and "on" or "off, tap to start")
end)

local WALK = "HeistBotWalk"
local function stop()
	running = false
	pcall(function()
		RunService:UnbindFromRenderStep(WALK)
	end)
	for _, c in connections do
		c:Disconnect()
	end
	gui:Destroy()
	env.__heist_bot = nil
end
env.__heist_bot = stop
note(VERSION .. " started")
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
for i, name in { "Vault", "Place", "Collect", "Bag", "Bank", "Defend" } do
	local b
	b = button(name, (i - 1) * 48, 46, function()
		on[name] = not on[name]
		b.TextColor3 = on[name] and GREEN or GRAY
	end, 33, 25)
	b.TextSize = 11
	b.TextColor3 = on[name] and GREEN or GRAY
end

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
	env.__heist_bot_spot, env.__heist_bot_small = panel.Position, small
end
fold = button("-", SHRINK_X, 30, function()
	setSmall(not small)
end)
if env.__heist_bot_small then
	-- the saved place is the small button's, so do not move it again
	local spot = panel.Position
	setSmall(true)
	panel.Position, env.__heist_bot_spot = spot, spot
end

-- after the game's own movement controls, so the bot's steps win while it has somewhere to go
RunService:BindToRenderStep(WALK, Enum.RenderPriority.Last.Value, function()
	local _, humanoid = body()
	if running and enabled and look and humanoid and humanoid.RootPart then
		-- your own ladder climbs toward wherever the camera looks
		local at = humanoid.RootPart.Position
		workspace.CurrentCamera.CFrame = CFrame.lookAt(at - look * 14 + Vector3.new(0, 6, 0), at)
	end
	if running and enabled and wish and humanoid then
		humanoid:Move(wish, false)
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

task.spawn(function()
	while running do
		local ok, found, risk = pcall(lookForThief)
		alarm, atRisk = ok and found or nil, ok and risk or 0
		task.wait(0.25)
	end
end)

task.spawn(function()
	while running do
		if enabled then
			local ok, problem = pcall(think)
			if not ok then
				note("error: " .. tostring(problem))
				warn("[heist bot] " .. tostring(problem))
				wish = nil
				task.wait(1)
			end
		end
		task.wait(0.15)
	end
end)
