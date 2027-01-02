-- Steal & Defend Pets money bot v1 (Roblox place 96713292621821, Luau, any executor, touch screen)
-- Plays the money loop by itself: buys the best wild pet you can afford, puts it on a stand (swapping out
-- your worst one), collects the cash pads and locks your base. It never outbids players and never spends Robux.
-- It walks and uses the game's own prompts: no remotes, no hooks. Drag the panel anywhere.

local Players = game:GetService("Players")
local RunService = game:GetService("RunService")
local UserInputService = game:GetService("UserInputService")
local PathfindingService = game:GetService("PathfindingService")
local ReplicatedStorage = game:GetService("ReplicatedStorage")
local me = Players.LocalPlayer

local env = getgenv and getgenv() or _G
if env.__pet_bot then
	env.__pet_bot() -- remove an earlier copy
end

local ISLAND, ISLAND_SIZE = Vector3.new(0, 0, 2000), 52 -- where wild pets walk around
local PAYBACK = 1500 -- seconds: skip a pet that takes longer than this to earn its price
local BETTER = 1.2 -- a replacement must earn at least this many times what it replaces
local MUTATION = { Golden = 1.5, Peppermint = 1.75, Diamond = 2, Galaxy = 2.5, Rainbow = 3, Admin = 3 }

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
panel.Size = UDim2.fromOffset(286, 30)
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

local main
local function say(text)
	local line = "Bot: " .. text
	if main.Text ~= line then
		main.Text = line
	end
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

local function clearWay(from, to, character)
	if flat(from - ISLAND).Magnitude > ISLAND_SIZE or flat(to - ISLAND).Magnitude > ISLAND_SIZE then
		return false
	end
	sight.FilterDescendantsInstances = { character, workspace:FindFirstChild("WildPetModels"), wild }
	local way = flat(to - from)
	local hit = workspace:Raycast(from - Vector3.new(0, 1.5, 0), way, sight)
	return not (hit and hit.Instance and hit.Instance.CanCollide)
end

-- Walks to where() until it is `near` studs away. Gives up when told to, when stuck, or out of time.
local function goTo(where, near, seconds, wanted)
	local started = os.clock()
	local path, step, aimed, pathAt = nil, 1, nil, -10
	local markAt, markTime, stuck = nil, 0, 0
	while running and enabled and os.clock() - started < seconds do
		local root, humanoid, character = body()
		local target = where()
		if not (root and target) or (wanted and not wanted()) then
			break
		end
		local now, here = os.clock(), root.Position
		if flat(target - here).Magnitude <= near then
			wish = nil
			return true
		end

		if not markAt or flat(here - markAt).Magnitude > 2 then
			markAt, markTime = here, now
		elseif now - markTime > 0.9 then
			stuck += 1
			markTime, path = now, nil
			humanoid.Jump = true
			if stuck > 6 then
				break
			end
		end

		if stuck % 2 == 0 and clearWay(here, target, character) then
			wish, path = flat(target - here).Unit, nil
		else
			if not path or flat(target - aimed).Magnitude > 7 then
				if now - pathAt > 0.5 then
					pathAt = now
					local try = PathfindingService:CreatePath({ AgentRadius = 2, AgentHeight = 5, AgentCanJump = true })
					local ok = pcall(function()
						try:ComputeAsync(here, target)
					end)
					if ok and try.Status == Enum.PathStatus.Success then
						path, step, aimed = try:GetWaypoints(), 2, target
					end
				end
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
				wish = flat(target - here).Unit
			end
		end
		task.wait(0.05)
	end
	wish = nil
	return false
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

local function hold(prompt, try)
	if try > 2 and fireproximityprompt then
		fireproximityprompt(prompt) -- the plain way did not work twice
		return
	end
	prompt:InputHoldBegin()
	task.wait(prompt.HoldDuration + 0.12)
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

local function collect(least)
	local visited = {}
	while running and enabled do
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
			hold(prompt, try)
			if waitFor(1, function()
				return marker.Parent == nil or marker:GetAttribute("OwnerUserId") ~= nil
			end) then
				break
			end
		end
		follow = nil
	end
	avoid[marker] = os.clock() + 4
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
	if waiting > 2 * money + 50 or (atHome and waiting > math.max(5, money * 0.05)) then
		collect(math.max(1, waiting * 0.03))
		return
	end
	if atHome then
		lockBase()
	end

	-- 3: the best pet on the island
	local list, walking = slots(stands, tools)
	local target = bestBuy(root, humanoid, list[1] or 0)
	if target then
		buy(target)
		return
	end

	-- 4: nothing to buy: meet the pets coming home, fetch cash, or wait on the island
	if walking > 0 or waiting > math.max(20, money * 0.3) then
		if atHome then
			say(string.format("waiting for %d pet%s  %s/s", walking, walking == 1 and "" or "s", short(income)))
			task.wait(0.3)
			if walking == 0 then
				collect(1)
			end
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

main = button("Bot: starting...", 0, 250, function()
	enabled = not enabled
	wish, follow = nil, nil
	main.TextColor3 = enabled and GREEN or GRAY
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
button("X", 256, 30, stop)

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
			wish, follow = nil, nil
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
