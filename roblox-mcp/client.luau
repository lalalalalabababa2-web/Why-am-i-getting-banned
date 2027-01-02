-- Roblox side of the bridge. bridge.js serves this file with its own address filled in.
local BASES = { "__BASES__" }

local request = request or http_request or (syn and syn.request) or (http and http.request)
assert(request, "[claude] this executor has no request() function")

local HttpService = game:GetService("HttpService")
local Players = game:GetService("Players")
local LogService = game:GetService("LogService")
local CollectionService = game:GetService("CollectionService")
local GuiService = game:GetService("GuiService")
local LocalPlayer = Players.LocalPlayer

local env = getgenv and getgenv() or _G
local session = HttpService:GenerateGUID(false)
env.__claude_bridge = session -- an older copy of this script sees this change and stops

local MAX_TEXT = 60000

------------------------------------------------------------------ text helpers

local function clean(s)
	s = tostring(s)
	if not utf8.len(s) then -- JSONEncode refuses invalid UTF-8
		s = string.gsub(s, "[\128-\255]", "?")
	end
	return s
end

local function clip(s, n)
	s = string.gsub(clean(s), "%s+", " ")
	if #s <= n then
		return s
	end
	return clean(string.sub(s, 1, n)) .. "..."
end

local function fix(n)
	if n ~= n or math.abs(n) == math.huge then
		return tostring(n)
	end
	local s = string.format("%.2f", n)
	s = string.gsub(s, "%.?0+$", "")
	return s == "-0" and "0" or s
end

local function vec(v)
	return fix(v.X) .. ", " .. fix(v.Y) .. ", " .. fix(v.Z)
end

local function get(inst, prop)
	local ok, v = pcall(function()
		return inst[prop]
	end)
	if ok then
		return v
	end
	return nil
end

local function num(v, default, low, high)
	return math.clamp(tonumber(v) or default, low, high)
end

------------------------------------------------------------------ instance refs

local refs, refOf, nextRef = {}, {}, 1
local MAX_REFS = 8000

local function ref(inst)
	local n = refOf[inst]
	if not n then
		n = nextRef
		nextRef += 1
		refs[n], refOf[inst] = inst, n
		local old = refs[n - MAX_REFS]
		if old then
			refs[n - MAX_REFS], refOf[old] = nil, nil
		end
	end
	return "#" .. n
end

local function label(inst)
	return string.format('%s %s "%s"', ref(inst), inst.ClassName, clip(inst.Name, 80))
end

local function resolve(target)
	target = tostring(target or "game")
	local n = string.match(target, "^#?(%d+)$")
	if n then
		return refs[tonumber(n)] or error("No instance has the ref #" .. n .. ". Look it up again.", 0)
	end
	local node = game
	for i, name in string.split(target, "/") do
		local lower = string.lower(name)
		local child
		if i == 1 and lower == "game" then
			child = game
		elseif i == 1 and lower == "workspace" then
			child = workspace
		elseif i == 1 and lower == "localplayer" then
			child = LocalPlayer
		elseif i == 1 and lower == "character" then
			child = LocalPlayer.Character
		else
			child = node:FindFirstChild(name)
			if not child and node == game then
				local ok, service = pcall(game.GetService, game, name)
				child = ok and service or nil
			end
		end
		if not child then
			error(string.format('"%s" was not found in %s.', name, node == game and "game" or node:GetFullName()), 0)
		end
		node = child
	end
	return node
end

env.Ref = function(n)
	return resolve("#" .. tostring(n))
end

------------------------------------------------------------------ values

local function show(v, depth, seen)
	local t = typeof(v)
	if t == "string" then
		return depth and string.format("%q", clean(v)) or clean(v)
	elseif t == "number" then
		return tostring(v)
	elseif t == "Instance" then
		return label(v)
	elseif t == "Vector3" then
		return "Vector3(" .. vec(v) .. ")"
	elseif t == "CFrame" then
		return "CFrame(at " .. vec(v.Position) .. "; facing " .. vec(v.LookVector) .. ")"
	elseif t == "table" then
		depth, seen = depth or 0, seen or {}
		if seen[v] then
			return "{already shown}"
		elseif depth >= 4 then
			return "{...}"
		end
		seen[v] = true
		local out, count = {}, 0
		for k, x in next, v do
			count += 1
			if count > 100 then
				table.insert(out, "...")
				break
			end
			local key = type(k) == "string" and clean(k) or "[" .. show(k, depth + 1, seen) .. "]"
			table.insert(out, string.rep("  ", depth + 1) .. key .. " = " .. show(x, depth + 1, seen))
		end
		if count == 0 then
			return "{}"
		end
		return "{\n" .. table.concat(out, "\n") .. "\n" .. string.rep("  ", depth) .. "}"
	end
	local ok, s = pcall(tostring, v)
	return clean(ok and s or t)
end

------------------------------------------------------------------ console

local console, consoleNext = {}, 1
local MAX_CONSOLE = 1000
local LEVEL = { MessageOutput = 0, MessageInfo = 0, MessageWarning = 1, MessageError = 2 }
local MARK = { [0] = "", [1] = "[warning] ", [2] = "[error] " }

local function record(message, messageType)
	console[consoleNext] = { level = LEVEL[messageType.Name] or 0, text = clip(message, 1000) }
	console[consoleNext - MAX_CONSOLE] = nil
	consoleNext += 1
end

pcall(function()
	for _, entry in LogService:GetLogHistory() do
		record(entry.message, entry.messageType)
	end
end)
local logConnection = LogService.MessageOut:Connect(record)

------------------------------------------------------------------ commands

local commands = {}

local function screenPoint(position)
	local camera = workspace.CurrentCamera
	local p, visible = camera:WorldToViewportPoint(position)
	return visible and string.format("on screen at %d,%d", p.X, p.Y) or "off screen"
end

local function rootOf(character)
	return character and (character:FindFirstChild("HumanoidRootPart") or get(character, "PrimaryPart"))
end

local function health(character)
	local humanoid = character and character:FindFirstChildOfClass("Humanoid")
	if not humanoid then
		return "no humanoid", nil
	end
	return "health " .. fix(humanoid.Health) .. "/" .. fix(humanoid.MaxHealth), humanoid
end

local function uiLines()
	local out = {}
	local view = workspace.CurrentCamera.ViewportSize
	local insetY = GuiService:GetGuiInset().Y
	local function visit(gui)
		for _, child in gui:GetChildren() do
			if #out >= 80 then
				return
			end
			if child:IsA("GuiObject") then
				if child.Visible then
					local pos, size = child.AbsolutePosition, child.AbsoluteSize
					local x, y = pos.X + size.X / 2, pos.Y + size.Y / 2
					local onScreen = x >= 0 and y >= -insetY and x <= view.X and y <= view.Y
					local text = (child:IsA("TextLabel") or child:IsA("TextButton") or child:IsA("TextBox")) and child.Text or ""
					if onScreen and size.X > 1 and size.Y > 1 and (child:IsA("GuiButton") or string.find(text, "%S")) then
						table.insert(out, string.format("  %s at %d,%d: %s", label(child), x, y, clip(text, 120)))
					end
					visit(child)
				end
			elseif child:IsA("ScreenGui") then
				if child.Enabled then
					visit(child)
				end
			elseif not child:IsA("BillboardGui") and not child:IsA("SurfaceGui") then
				visit(child)
			end
		end
	end
	local playerGui = LocalPlayer:FindFirstChildOfClass("PlayerGui")
	if playerGui then
		visit(playerGui)
	end
	return out
end

function commands.look(args)
	local radius = num(args.radius, 80, 5, 500)
	local out = {}
	local function add(...)
		table.insert(out, string.format(...))
	end
	local camera = workspace.CurrentCamera
	local character = LocalPlayer.Character
	local root = rootOf(character)
	local here = root and root.Position or camera.CFrame.Position

	add("Screen %d x %d. Positions are in studs; Y is up.", camera.ViewportSize.X, camera.ViewportSize.Y)
	if root then
		local hp, humanoid = health(character)
		local tool = character:FindFirstChildOfClass("Tool")
		add("Me: %s at %s, facing %s, %s, moving %s studs/s%s%s", label(character), vec(here), vec(root.CFrame.LookVector), hp,
			fix(root.AssemblyLinearVelocity.Magnitude), humanoid and ", " .. humanoid:GetState().Name or "",
			tool and ", holding " .. label(tool) or "")
	else
		add("Me: no character right now")
	end
	add("Camera: at %s, looking %s", vec(camera.CFrame.Position), vec(camera.CFrame.LookVector))

	local others = {}
	for _, player in Players:GetPlayers() do
		if player ~= LocalPlayer then
			local theirRoot = rootOf(player.Character)
			local far = theirRoot and (theirRoot.Position - here).Magnitude or math.huge
			local line = theirRoot
					and string.format("%s studs away at %s, %s, %s", fix(far), vec(theirRoot.Position), health(player.Character), screenPoint(theirRoot.Position))
				or "no character"
			table.insert(others, { far, string.format("  %s team %s: %s", label(player), player.Team and player.Team.Name or "none", line) })
		end
	end
	table.sort(others, function(a, b)
		return a[1] < b[1]
	end)
	add("\nOther players (%d):", #others)
	for i = 1, math.min(#others, 40) do
		table.insert(out, others[i][2])
	end

	local params = OverlapParams.new()
	params.FilterType = Enum.RaycastFilterType.Exclude
	params.FilterDescendantsInstances = { character }
	params.MaxParts = 3000
	local parts = workspace:GetPartBoundsInRadius(here, radius, params)
	local groups, list = {}, {}
	for _, part in parts do
		local thing = part:FindFirstAncestorOfClass("Model") or part
		if not thing:IsA("Terrain") then
			local far = (part.Position - here).Magnitude
			local g = groups[thing]
			if not g then
				g = { thing = thing, far = far, part = part, count = 0 }
				groups[thing] = g
				table.insert(list, g)
			elseif far < g.far then
				g.far, g.part = far, part
			end
			g.count += 1
		end
	end
	table.sort(list, function(a, b)
		return a.far < b.far
	end)
	add("\nWithin %s studs (%d things, nearest first):", fix(radius), #list)
	for i = 1, math.min(#list, 50) do
		local g = list[i]
		local speed = g.part.AssemblyLinearVelocity.Magnitude
		add("  %s %s studs away at %s, size %s%s%s, %s", label(g.thing), fix(g.far), vec(g.part.Position), vec(g.part.Size),
			g.count > 1 and " (" .. g.count .. " parts)" or "", speed > 0.5 and ", moving " .. fix(speed) .. " studs/s" or "",
			screenPoint(g.part.Position))
	end

	local ui = uiLines()
	add("\nText and buttons on screen (%d):", #ui)
	table.move(ui, 1, #ui, #out + 1, out)
	return table.concat(out, "\n")
end

function commands.tree(args)
	local depth = num(args.depth, 2, 1, 8)
	local root = resolve(args.target)
	local out, full = { label(root) }, false
	local function visit(inst, level)
		local children = inst:GetChildren()
		for i, child in children do
			if #out >= 600 then
				full = true
				return
			elseif i > 80 then
				table.insert(out, string.rep("  ", level) .. "... and " .. (#children - 80) .. " more")
				return
			end
			-- a few services refuse to be read by scripts
			local ok, line, count = pcall(function()
				return label(child), #child:GetChildren()
			end)
			if ok then
				local hidden = level == depth and count > 0
				table.insert(out, string.rep("  ", level) .. line .. (hidden and " (" .. count .. " children)" or ""))
				if level < depth then
					visit(child, level + 1)
				end
			end
		end
	end
	visit(root, 1)
	if full then
		table.insert(out, "Cut at 600 lines. Use a smaller depth or a deeper target.")
	end
	return table.concat(out, "\n")
end

local COMMON = string.split(
	"Position CFrame Size Color Material Transparency Anchored CanCollide CanTouch AssemblyLinearVelocity "
		.. "AssemblyAngularVelocity PrimaryPart Health MaxHealth WalkSpeed JumpPower JumpHeight MoveDirection HipHeight "
		.. "Value Enabled Visible Text AbsolutePosition AbsoluteSize ZIndex Image BackgroundColor3 Team TeamColor UserId "
		.. "DisplayName Character Adornee MaxActivationDistance HoldDuration ActionText ObjectText SoundId Playing Volume "
		.. "AnimationId MeshId TextureID FieldOfView CameraType CameraSubject ViewportSize Gravity ClockTime Disabled "
		.. "RequiresHandle ToolTip Part0 Part1 C0 C1 MaxForce VectorVelocity Throttle Steer MaxSpeed Torque",
	" "
)

function commands.inspect(args)
	local inst = resolve(args.target)
	local out = { label(inst), "Path: " .. clean(inst:GetFullName()) }
	local names, seen = {}, {}
	local function want(list)
		for _, name in list do
			if not seen[name] then
				seen[name] = true
				table.insert(names, name)
			end
		end
	end
	want(args.properties or {})
	local asked = #names
	want(COMMON)
	for i, name in names do
		local ok, v = pcall(function()
			return inst[name]
		end)
		-- a child can have the name of a property the class does not have
		if ok and not (typeof(v) == "Instance" and v.Parent == inst and v.Name == name) then
			table.insert(out, "  " .. name .. " = " .. show(v, 0))
		elseif i <= asked then
			table.insert(out, "  " .. name .. ": no such property, or not readable")
		end
	end
	for name, v in inst:GetAttributes() do
		table.insert(out, "  attribute " .. clean(name) .. " = " .. show(v, 0))
	end
	local tags = CollectionService:GetTags(inst)
	if #tags > 0 then
		table.insert(out, "  tags: " .. clean(table.concat(tags, ", ")))
	end
	table.insert(out, "  children: " .. #inst:GetChildren())
	return table.concat(out, "\n")
end

function commands.find(args)
	local limit = num(args.limit, 50, 1, 300)
	local name = args.name and string.lower(args.name)
	if not name and not args.class then
		error("Give a name, a class, or both.", 0)
	end
	local out, total = {}, 0
	for i, inst in resolve(args.target):GetDescendants() do
		if i % 20000 == 0 then
			task.wait() -- keep big maps from stalling the game
		end
		pcall(function()
			if (not name or string.find(string.lower(inst.Name), name, 1, true)) and (not args.class or inst:IsA(args.class)) then
				total += 1
				if total <= limit then
					table.insert(out, label(inst) .. " in " .. clean(inst.Parent and inst.Parent:GetFullName() or "nil"))
				end
			end
		end)
	end
	table.insert(out, 1, total .. " found" .. (total > limit and ", showing " .. limit or ""))
	return table.concat(out, "\n")
end

function commands.read_script(args)
	local inst = resolve(args.target)
	if not inst:IsA("LuaSourceContainer") then
		error(label(inst) .. " is not a script.", 0)
	elseif not decompile then
		error("This executor has no decompile().", 0)
	end
	local lines = string.split(clean(decompile(inst)), "\n")
	local first = num(args.from_line, 1, 1, math.max(#lines, 1))
	local last = math.min(first + num(args.lines, 400, 1, 2000) - 1, #lines)
	return string.format("%s, lines %d-%d of %d\n", label(inst), first, last, #lines) .. table.concat(lines, "\n", first, last)
end

function commands.console(args)
	local limit = num(args.limit, 60, 1, 500)
	local least = args.level == "errors" and 2 or args.level == "warnings" and 1 or 0
	local out = {}
	for i = consoleNext - 1, math.max(1, consoleNext - MAX_CONSOLE), -1 do
		local entry = console[i]
		if entry and entry.level >= least and (not args.contains or string.find(entry.text, args.contains, 1, true)) then
			table.insert(out, 1, MARK[entry.level] .. entry.text)
			if #out >= limit then
				break
			end
		end
	end
	return #out > 0 and table.concat(out, "\n") or "Nothing in the console matches."
end

function commands.run_lua(args)
	local code = tostring(args.code)
	local fn = loadstring("return " .. code, "=claude")
	local err
	if not fn then
		fn, err = loadstring(code, "=claude")
	end
	if not fn then
		error("Did not compile: " .. clean(err), 0)
	end
	local out = {}
	local function capture(mark, original)
		return function(...)
			local parts = table.pack(...)
			for i = 1, parts.n do
				parts[i] = show(parts[i])
			end
			if #out < 500 then
				table.insert(out, mark .. table.concat(parts, " "))
			end
			original(...)
		end
	end
	if setfenv and getfenv then
		local base = getfenv(fn)
		setfenv(fn, setmetatable({ print = capture("", print), warn = capture("[warning] ", warn) }, { __index = base, __newindex = base }))
	end
	local result = table.pack(xpcall(fn, function(e)
		return show(e) .. "\n" .. debug.traceback(nil, 2)
	end))
	if not result[1] then
		table.insert(out, "Error: " .. clean(result[2]))
		error(table.concat(out, "\n"), 0)
	end
	for i = 2, result.n do
		table.insert(out, "=> " .. show(result[i], 0))
	end
	return #out > 0 and table.concat(out, "\n") or "Done. It printed and returned nothing."
end

------------------------------------------------------------------ connection

local base

local function post(action, body, url)
	body.session = session
	local response = request({
		Url = (url or base) .. "/" .. action,
		Method = "POST",
		Headers = { ["Content-Type"] = "application/json" },
		Body = HttpService:JSONEncode(body),
	})
	if not response or response.StatusCode ~= 200 then
		error("HTTP " .. tostring(response and response.StatusCode), 0)
	end
	return HttpService:JSONDecode(response.Body)
end

local function hello()
	local executor = "unknown executor"
	pcall(function()
		executor = table.concat({ (identifyexecutor or getexecutorname)() }, " ")
	end)
	local gameName = "place " .. game.PlaceId
	pcall(function()
		gameName = game:GetService("MarketplaceService"):GetProductInfo(game.PlaceId).Name
	end)
	local info = {
		game = clean(gameName),
		placeId = string.format("%d", game.PlaceId),
		player = clean(LocalPlayer.Name),
		executor = clean(executor),
		read_script = decompile and "available" or "not available (no decompile)",
	}
	local problem
	for _, url in BASES do
		local ok, err = pcall(post, "hello", { info = info }, url)
		if ok then
			base = url
			return true
		end
		problem = err
	end
	return false, problem
end

local function run(command)
	local handler = commands[command.name]
	local ok, text = pcall(function()
		return (handler or error("The loaded script is older than the bridge. Run the loader again.", 0))(command.args or {})
	end)
	text = clean(text)
	if #text > MAX_TEXT then
		text = clean(string.sub(text, 1, MAX_TEXT)) .. "\n... cut, the result was " .. #text .. " bytes"
	end
	for _ = 1, 3 do
		if pcall(post, "result", { id = command.id, ok = ok, text = text }) then
			return
		end
		task.wait(1)
	end
end

local function current()
	return env.__claude_bridge == session
end

local connected, problem = hello()
if not connected then
	logConnection:Disconnect()
	error("[claude] could not reach the bridge (is it running in Termux?): " .. tostring(problem), 0)
end
print("[claude] connected")

-- come back by itself after a teleport, where the executor can do that
local queueOnTeleport = queue_on_teleport or queueonteleport or (syn and syn.queue_on_teleport)
if queueOnTeleport then
	LocalPlayer.OnTeleport:Connect(function(state)
		if state == Enum.TeleportState.Started and current() then
			queueOnTeleport(string.format(
				'if not game:IsLoaded() then game.Loaded:Wait() end loadstring((request or http_request)({Url=%q,Method="GET"}).Body)()',
				base .. "/client"
			))
		end
	end)
end

task.spawn(function()
	local failures = 0
	while current() do
		local ok, reply = pcall(post, "poll", {})
		if not ok then
			failures += 1
			if failures == 3 then
				warn("[claude] lost the bridge, still trying")
			end
			task.wait(math.min(failures, 5))
		elseif reply.stop then
			break
		else
			if failures >= 3 then
				print("[claude] back")
			end
			failures = 0
			if reply.hello and not hello() then
				task.wait(2)
			end
			for _, command in reply.commands or {} do
				task.spawn(run, command)
			end
		end
	end
	logConnection:Disconnect()
end)
