-- THE BLEAK survivor helper v4 (Roblox place 127962920034579, Luau, any executor, touch screen)
-- Monster glow and distance through walls, a RUN warning, and markers for survivors, coins, tasers and gates.
-- Drag the panel anywhere. The markers only draw on your screen; no remotes, no hooks.
-- When the monster grabs you, it taps the screen fast for you (16 taps break you free).
-- Auto dodge double-taps your jump button (the game's dive) when the monster gets within grabbing range.
-- The speed button (off at first) really moves you faster, which the server can see.

local Players = game:GetService("Players")
local UserInputService = game:GetService("UserInputService")
local me = Players.LocalPlayer
local hasInput, Input = pcall(function()
	return game:GetService("VirtualInputManager")
end)

local env = getgenv and getgenv() or _G
if env.__bleak_helper then
	env.__bleak_helper() -- remove an earlier copy
end

local RUN, CLOSE = 45, 90 -- studs: big warning, small warning
local MOST = { coins = 12, tasers = 8, gates = 4 } -- only the nearest few, to keep the phone fast
local TICK = 0.1
local BOOSTS = { 1, 1.15, 1.3, 1.5 } -- steps of the speed button

local RED, ORANGE = Color3.fromRGB(255, 60, 60), Color3.fromRGB(255, 170, 60)
local GREEN, GRAY = Color3.fromRGB(110, 230, 130), Color3.fromRGB(150, 150, 150)
local DARK = Color3.fromRGB(25, 25, 30)
local COLORS = {
	monster = RED,
	survivors = GREEN,
	coins = Color3.fromRGB(255, 220, 80),
	tasers = Color3.fromRGB(90, 200, 255),
	gates = Color3.fromRGB(200, 150, 255),
}

local show = env.__bleak_show or { monster = true, survivors = false, coins = true, tasers = true, gates = true }
env.__bleak_show = show

local running = true
local connections = {}
local home = gethui and gethui() or game:GetService("CoreGui")

------------------------------------------------------------------ panel

local gui = Instance.new("ScreenGui")
gui.Name = "HelperBleak"
gui.ResetOnSpawn = false
gui.Parent = home

local marks = Instance.new("Folder")
marks.Name = "HelperBleakMarks"
marks.Parent = home

local panel = Instance.new("Frame")
panel.Size = UDim2.fromOffset(238, 30)
panel.Position = env.__bleak_spot or UDim2.new(0.5, -119, 0, 60)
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
			env.__bleak_spot = panel.Position
		end
	end
end))
table.insert(connections, UserInputService.InputEnded:Connect(function(input)
	if input == finger or (finger and input.UserInputType == Enum.UserInputType.MouseButton1) then
		finger = nil
	end
end))

local function button(text, x, y, width, onTap)
	local b = Instance.new("TextButton")
	b.Size, b.Position = UDim2.fromOffset(width, 28), UDim2.fromOffset(x, y)
	b.BackgroundColor3, b.BackgroundTransparency = DARK, 0.25
	b.TextColor3, b.TextSize, b.Font, b.Text = GREEN, 13, Enum.Font.GothamBold, text
	Instance.new("UICorner").Parent = b
	b.Parent = panel
	table.insert(connections, b.InputBegan:Connect(grab))
	table.insert(connections, b.Activated:Connect(function()
		if not dragged then
			onTap(b)
		end
	end))
	return b
end

local rows, open = {}, true
local function fold()
	for _, b in rows do
		b.Visible = open
	end
end

local status = button("starting...", 0, 0, 204, function()
	open = not open
	fold()
end)

for i, name in { "monster", "survivors", "coins", "tasers", "gates" } do
	local column, line = (i - 1) % 3, (i - 1) // 3
	local b = button(name, column * 80, 32 + line * 32, 76, function(b)
		show[name] = not show[name]
		b.TextColor3 = show[name] and COLORS[name] or GRAY
	end)
	b.TextColor3 = show[name] and COLORS[name] or GRAY
	table.insert(rows, b)
end

------------------------------------------------------------------ speed

-- The game works out running, slides and dives from the character's BaseSpeed, so that one number is raised.
-- `normal` is what the game last asked for; it changes by itself, for example when you turn into the monster.
local boost = env.__bleak_boost or 1
local boostBody, normal, given

local function applySpeed()
	local body = me.Character
	if body ~= boostBody then
		boostBody, normal, given = body, nil, nil
	end
	local now = body and body:GetAttribute("BaseSpeed")
	if type(now) ~= "number" then
		return
	end
	if now ~= given then
		normal = now
	end
	local want = normal * BOOSTS[boost]
	if now ~= want then
		body:SetAttribute("BaseSpeed", want)
	end
	given = BOOSTS[boost] ~= 1 and want or nil
end

local function speedText()
	return boost == 1 and "speed off" or string.format("speed +%d%%", math.floor((BOOSTS[boost] - 1) * 100 + 0.5))
end

local speedButton = button(speedText(), 160, 64, 76, function(b)
	boost = boost % #BOOSTS + 1
	env.__bleak_boost = boost
	b.Text = speedText()
	b.TextColor3 = boost == 1 and GRAY or ORANGE
	applySpeed()
end)
speedButton.TextColor3 = boost == 1 and GRAY or ORANGE
speedButton.TextSize = 11
table.insert(rows, speedButton)

------------------------------------------------------------------ breaking free

local FINGER, TAP_EVERY = 8, 0.08 -- about 12 taps a second
local free = env.__bleak_free ~= false

table.insert(rows, button(free and "break free: on" or "break free: off", 0, 96, 116, function(b)
	free = not free
	env.__bleak_free = free
	b.Text = free and "break free: on" or "break free: off"
	b.TextColor3 = free and GREEN or GRAY
end))
rows[#rows].TextColor3 = free and GREEN or GRAY

local function tap()
	local at = workspace.CurrentCamera.ViewportSize * Vector2.new(0.5, 0.4) -- empty screen, away from the buttons
	local ok = pcall(function()
		Input:SendTouchEvent(FINGER, 0, at.X, at.Y)
		task.wait(0.02)
		Input:SendTouchEvent(FINGER, 2, at.X, at.Y)
	end)
	if not ok then
		pcall(function()
			Input:SendKeyEvent(true, Enum.KeyCode.Space, false, game)
			Input:SendKeyEvent(false, Enum.KeyCode.Space, false, game)
		end)
	end
end

task.spawn(function()
	while running do
		if free and hasInput and me:GetAttribute("Grabbed") and not me:GetAttribute("Dead") then
			tap()
			task.wait(TAP_EVERY - 0.02)
		else
			task.wait(0.05)
		end
	end
end)

------------------------------------------------------------------ dodging

local GRAB = 9 -- studs: the monster grabs from 7, plus a little
local DIVE_TIME = 0.17 -- seconds from deciding to being in the dive
local DIVE_REST = 1.7
local dodge = env.__bleak_dodge ~= false
local dodgedAt = -10
local offset = Vector2.zero -- what to add to a button's position for a touch (the top bar)

table.insert(rows, button(dodge and "dodge: on" or "dodge: off", 120, 96, 116, function(b)
	dodge = not dodge
	env.__bleak_dodge = dodge
	b.Text = dodge and "dodge: on" or "dodge: off"
	b.TextColor3 = dodge and GREEN or GRAY
end))
rows[#rows].TextColor3 = dodge and GREEN or GRAY

-- One tap on empty screen shows whether touches land shifted.
local function calibrate()
	local aim = workspace.CurrentCamera.ViewportSize * Vector2.new(0.5, 0.4)
	local landed
	local connection = UserInputService.InputBegan:Connect(function(input)
		if input.UserInputType == Enum.UserInputType.Touch then
			local at = Vector2.new(input.Position.X, input.Position.Y)
			if math.abs(at.X - aim.X) < 5 and math.abs(at.Y - aim.Y) < 90 then
				landed = at
			end
		end
	end)
	tap()
	task.wait(0.1)
	connection:Disconnect()
	if landed then
		offset = aim - landed
	end
end

local function dive()
	local pad = me.PlayerGui:FindFirstChild("TouchGui")
	local jump = pad and pad:FindFirstChild("JumpButton", true)
	if not (jump and jump.Visible) then
		return
	end
	local at = jump.AbsolutePosition + jump.AbsoluteSize / 2 + offset
	-- the game wants the second jump 0.07 to 0.35 seconds after the first
	for press = 1, 2 do
		pcall(function()
			Input:SendTouchEvent(FINGER, 0, at.X, at.Y)
			task.wait(0.03)
			Input:SendTouchEvent(FINGER, 2, at.X, at.Y)
		end)
		if press == 1 then
			task.wait(0.08)
		end
	end
end

local sight = RaycastParams.new()
sight.FilterType = Enum.RaycastFilterType.Exclude

local lastFar, lastAt = {}, {}

-- true when the monster will be close enough to grab by the time a dive starts
local function inReach(root, now)
	for _, player in Players:GetPlayers() do
		local body = player ~= me and player.Character
		local part = body and (player:GetAttribute("Role") == "Monster" or body:GetAttribute("Monster") ~= nil)
			and body:FindFirstChild("HumanoidRootPart")
		if part then
			local far = (part.Position - root.Position).Magnitude
			local since = now - (lastAt[player] or 0)
			local closing = since < 0.3 and since > 0 and (lastFar[player] - far) / since or 0
			lastFar[player], lastAt[player] = far, now
			if far - math.clamp(closing, 0, 60) * DIVE_TIME < GRAB then
				sight.FilterDescendantsInstances = { body, me.Character }
				local wall = far > 5 and workspace:Raycast(root.Position, part.Position - root.Position, sight)
				if not (wall and wall.Instance and wall.Instance.CanCollide) then
					return true
				end
			end
		end
	end
	return false
end

task.spawn(function()
	if hasInput then
		calibrate()
	end
	while running do
		local now = os.clock()
		local root = me.Character and me.Character:FindFirstChild("HumanoidRootPart")
		local able = dodge and hasInput and root and me:GetAttribute("Role") == "Survivor" and me:GetAttribute("InRound")
			and not (me:GetAttribute("Grabbed") or me:GetAttribute("Dead") or me:GetAttribute("Thrown") or me:GetAttribute("Downed"))
		if able then
			local ok, near = pcall(inReach, root, now)
			if ok and near and now - dodgedAt > DIVE_REST then
				dodgedAt = now
				dive()
			end
		end
		task.wait(0.04)
	end
end)

local banner = Instance.new("TextLabel")
banner.Size, banner.Position = UDim2.new(1, 0, 0, 44), UDim2.new(0, 0, 0.2, 0)
banner.BackgroundTransparency = 1
banner.TextColor3, banner.TextSize, banner.Font, banner.Text = RED, 34, Enum.Font.GothamBlack, ""
banner.TextStrokeTransparency = 0.2
banner.Visible = false
banner.Parent = gui

------------------------------------------------------------------ marks in the world

-- One mark per thing, kept while the thing is shown. `seen` is the round of drawing it was last wanted in.
local marked, round = {}, 0

local function mark(target, adornee, text, color, glow)
	local m = marked[target]
	if m and (m.adornee ~= adornee or m.shape ~= glow) then
		m.board:Destroy()
		if m.glow then
			m.glow:Destroy()
		end
		m = nil
	end
	if not m then
		local board = Instance.new("BillboardGui")
		board.Size = UDim2.fromOffset(150, 20)
		board.AlwaysOnTop = true
		board.StudsOffsetWorldSpace = Vector3.new(0, glow and 4 or 1.5, 0)
		board.Adornee = adornee
		local label = Instance.new("TextLabel")
		label.Size = UDim2.fromScale(1, 1)
		label.BackgroundTransparency = 1
		label.TextSize, label.Font = glow and 15 or 12, Enum.Font.GothamBold
		label.TextStrokeTransparency = 0.3
		label.Parent = board
		board.Parent = marks
		m = { board = board, label = label, adornee = adornee, shape = glow }
		if glow then
			local light = Instance.new("Highlight")
			light.DepthMode = Enum.HighlightDepthMode.AlwaysOnTop
			light.FillTransparency = 0.5
			light.Adornee = glow
			light.Parent = marks
			m.glow = light
		end
		marked[target] = m
	end
	m.seen = round
	if m.text ~= text then
		m.text = text
		m.label.Text = text
	end
	if m.color ~= color then
		m.color = color
		m.label.TextColor3 = color
		if m.glow then
			m.glow.FillColor, m.glow.OutlineColor = color, color
		end
	end
end

local function sweep()
	for target, m in marked do
		if m.seen ~= round then
			m.board:Destroy()
			if m.glow then
				m.glow:Destroy()
			end
			marked[target] = nil
		end
	end
end

------------------------------------------------------------------ reading the round

local function partOf(thing)
	if thing:IsA("BasePart") then
		return thing
	end
	return thing:IsA("Model") and thing.PrimaryPart or thing:FindFirstChildWhichIsA("BasePart", true)
end

-- everyone in the round: real players and the game's bots
local function everyone()
	local list, owned = {}, {}
	for _, player in Players:GetPlayers() do
		local body = player.Character
		if body then
			owned[body] = true
			if player ~= me and player:GetAttribute("InRound") then
				local hunter = player:GetAttribute("Role") == "Monster" or body:GetAttribute("Monster") ~= nil
				table.insert(list, { body = body, name = player.DisplayName, monster = hunter })
			end
		end
	end
	for _, body in workspace:GetChildren() do
		if body:IsA("Model") and not owned[body] and body:FindFirstChildOfClass("Humanoid") then
			table.insert(list, { body = body, name = "bot", monster = body:GetAttribute("Monster") ~= nil })
		end
	end
	return list
end

-- the nearest few things in a folder of the map
local function nearest(folder, from, most, wanted)
	local found = {}
	for _, thing in folder and folder:GetChildren() or {} do
		local part = (not wanted or wanted(thing)) and partOf(thing)
		if part then
			table.insert(found, { thing = thing, part = part, far = (part.Position - from).Magnitude })
		end
	end
	table.sort(found, function(a, b)
		return a.far < b.far
	end)
	for i = #found, most + 1, -1 do
		found[i] = nil
	end
	return found
end

local function side(from, to)
	local camera = workspace.CurrentCamera.CFrame
	local look, right = camera.LookVector, camera.RightVector
	local way = to - from
	local ahead = way.X * look.X + way.Z * look.Z
	local across = way.X * right.X + way.Z * right.Z
	if math.abs(ahead) >= math.abs(across) then
		return ahead > 0 and "AHEAD" or "BEHIND YOU"
	end
	return across > 0 and "RIGHT" or "LEFT"
end

local function setStatus(text, color)
	if status.Text ~= text then
		status.Text = text
	end
	status.TextColor3 = color
end

local function warnWith(text)
	banner.Visible = text ~= nil
	if text and banner.Text ~= text then
		banner.Text = text
	end
end

local function update()
	round += 1
	local character = me.Character
	local root = character and character:FindFirstChild("HumanoidRootPart")
	if not (root and me:GetAttribute("InRound")) then
		warnWith(nil)
		setStatus("waiting for a round", GRAY)
		sweep()
		return
	end
	local here = root.Position
	local hunting = me:GetAttribute("Role") == "Monster"

	local danger, dangerAt
	for _, one in everyone() do
		local part = one.body:FindFirstChild("HumanoidRootPart")
		local humanoid = one.body:FindFirstChildOfClass("Humanoid")
		if part and humanoid and humanoid.Health > 0 then
			local far = (part.Position - here).Magnitude
			if one.monster then
				if not danger or far < danger then
					danger, dangerAt = far, part.Position
				end
				if show.monster then
					-- the real body is a model inside the (invisible) character
					local look = one.body:FindFirstChild("MonsterBody") or one.body
					mark(one.body, part, string.format("MONSTER %d", far), RED, look)
				end
			elseif show.survivors then
				local armed = one.body:FindFirstChild("HeldTaser") and " [taser]" or ""
				mark(one.body, part, string.format("%s %d%s", one.name, far, armed), COLORS.survivors)
			end
		end
	end

	local map = workspace:FindFirstChild("Map")
	if map then
		if show.coins then
			for _, f in nearest(map:FindFirstChild("Coins"), here, MOST.coins) do
				mark(f.thing, f.part, string.format("$ %d", f.far), COLORS.coins)
			end
		end
		if show.tasers then
			for _, f in nearest(map:FindFirstChild("Pickups"), here, MOST.tasers) do
				mark(f.thing, f.part, string.format("TASER %d", f.far), COLORS.tasers)
			end
		end
		if show.gates then
			local function usable(gate)
				return gate:GetAttribute("State") == "Open" and gate:GetAttribute("Ready") ~= false
			end
			for _, f in nearest(map:FindFirstChild("Gates"), here, MOST.gates, usable) do
				local button = f.thing:FindFirstChild("GatePromptAnchor") or f.part
				mark(f.thing, button, string.format("GATE %d", (button.Position - here).Magnitude), COLORS.gates)
			end
		end
	end
	sweep()

	if hunting then
		warnWith(nil)
		setStatus("you are the monster", ORANGE)
	elseif not danger then
		warnWith(nil)
		setStatus("no monster yet", GREEN)
	else
		local where = side(here, dangerAt)
		setStatus(string.format("monster %d  %s", danger, where), danger < RUN and RED or danger < CLOSE and ORANGE or GREEN)
		warnWith(danger < RUN and "RUN!  " .. where or nil)
	end
end

------------------------------------------------------------------ loop

local function stop()
	running = false
	boost = 1
	pcall(applySpeed) -- back to normal speed
	for _, c in connections do
		c:Disconnect()
	end
	gui:Destroy()
	marks:Destroy()
	env.__bleak_helper = nil
end
env.__bleak_helper = stop
button("X", 208, 0, 28, stop)

local complained = false
while running do
	local ok, problem = pcall(function()
		applySpeed()
		update()
	end)
	if not ok and running then
		if not complained then
			complained = true
			warn("[bleak helper] " .. tostring(problem))
		end
		setStatus("error, see console", RED)
	end
	task.wait(TICK)
end
