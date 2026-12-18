#include "menu.h"

#include "widgets.h"

#include <algorithm>
#include <cmath>
#include <cstdio>
#include <cstring>
#include <ctime>

static const char* kName = "nyx"; // shown in the sidebar and watermark

struct TabInfo {
    const char* name;
    const char* blurb;
};
static const TabInfo kTabs[] = {
    {"Combat",   "Aim assist, trigger and recoil"},
    {"Visuals",  "ESP and world rendering"},
    {"Player",   "Movement and player state"},
    {"Settings", "Menu, overlay and configs"},
};
static constexpr int kTabCount = 4;

static ImVec4 Hex(unsigned rgb, float a = 1.0f) {
    return ImVec4(((rgb >> 16) & 255) / 255.0f, ((rgb >> 8) & 255) / 255.0f, (rgb & 255) / 255.0f, a);
}

// Outlined text, readable over anything (the ESP look).
static void ShadowText(ImDrawList* dl, ImVec2 p, ImU32 col, const char* text) {
    p = ImVec2(std::round(p.x), std::round(p.y));
    ImU32 black = ImGui::GetColorU32(Hex(0x000000, 0.85f));
    dl->AddText(ImVec2(p.x + 1, p.y + 1), black, text);
    dl->AddText(p, col, text);
}

void Menu::Init() {
    if (cfg::Load(settings, "default")) ui::Notify("Loaded config \"default\"");
    scaleDraft_ = settings.menu.scale;
}

void Menu::Frame() {
    Hotkeys();
    DrawScene();
    DrawOverlay();
    DrawWindow();
    ui::DrawNotifications();
}

void Menu::Hotkeys() {
    if (ui::Capturing() || ImGui::GetIO().WantTextInput) return;
    Settings& s = settings;

    if (s.menu.toggleKey != ImGuiKey_None && ImGui::IsKeyPressed(s.menu.toggleKey, false)) open = !open;

    if (s.menu.panicKey != ImGuiKey_None && ImGui::IsKeyPressed(s.menu.panicKey, false)) {
        for (auto& f : Features(s)) *f.enabled = false;
        open = false;
        ui::Notify("Panic: everything off");
    }

    for (auto& f : Features(s)) {
        if (!f.bind) continue;
        bool was = f.bind->on;
        f.bind->update();
        if (*f.enabled && f.bind->mode == BindMode::Toggle && f.bind->on != was)
            ui::Notify("%s: %s", f.name, f.bind->on ? "on" : "off");
    }
}

// Stands in for the game until the menu is drawn inside one.
void Menu::DrawScene() {
    ImDrawList* dl = ImGui::GetBackgroundDrawList();
    ImVec2 ds = ImGui::GetIO().DisplaySize;
    ImU32 top = ImGui::GetColorU32(Hex(0x14161D)), bottom = ImGui::GetColorU32(Hex(0x08090C));
    dl->AddRectFilledMultiColor(ImVec2(0, 0), ds, top, top, bottom, bottom);
    float step = ui::Px(48);
    ImU32 grid = ImGui::GetColorU32(Hex(0xFFFFFF, 0.025f));
    for (float x = std::fmod(ds.x * 0.5f, step); x < ds.x; x += step) dl->AddLineV(std::round(x), 0, ds.y, grid);
    for (float y = std::fmod(ds.y * 0.5f, step); y < ds.y; y += step) dl->AddLineH(0, ds.x, std::round(y), grid);

    char hint[96];
    std::snprintf(hint, sizeof hint, "game goes here  \xC2\xB7  %s opens the menu", KeyName(settings.menu.toggleKey));
    ImVec2 ts = ImGui::CalcTextSize(hint);
    dl->AddText(ImVec2(std::round((ds.x - ts.x) * 0.5f), ds.y - ts.y - ui::Px(18)), ImGui::GetColorU32(Hex(0xFFFFFF, 0.22f)), hint);
}

void Menu::DrawOverlay() {
    Settings& s = settings;
    ImDrawList* dl = ImGui::GetBackgroundDrawList();
    ImVec2 ds = ImGui::GetIO().DisplaySize;
    ImVec2 c(std::round(ds.x * 0.5f), std::round(ds.y * 0.5f));

    // Aim FOV circle: the angle's share of the camera's half-FOV, projected onto half the screen width.
    if (s.aim.enabled && s.aim.drawFov) {
        const float deg = 3.14159265f / 180.0f;
        float r = std::tan(s.aim.fov * 0.5f * deg) / std::tan(s.world.cameraFov * 0.5f * deg) * ds.x * 0.5f;
        dl->AddCircle(c, r, ImGui::GetColorU32(s.aim.fovColor), 0, std::max(1.0f, ui::Px(1.5f)));
    }

    if (s.world.crosshair) {
        float gap = ui::Px(4), len = ui::Px(7), th = std::max(2.0f, ui::Px(2));
        ImU32 col = ImGui::GetColorU32(s.world.crosshairColor), outline = ImGui::GetColorU32(Hex(0x000000, 0.8f));
        auto bar = [&](ImVec2 a, ImVec2 b) {
            dl->AddRectFilled(ImVec2(a.x - 1, a.y - 1), ImVec2(b.x + 1, b.y + 1), outline);
            dl->AddRectFilled(a, b, col);
        };
        float h = th * 0.5f;
        bar(ImVec2(c.x - gap - len, c.y - h), ImVec2(c.x - gap, c.y + h));
        bar(ImVec2(c.x + gap, c.y - h), ImVec2(c.x + gap + len, c.y + h));
        bar(ImVec2(c.x - h, c.y - gap - len), ImVec2(c.x + h, c.y - gap));
        bar(ImVec2(c.x - h, c.y + gap), ImVec2(c.x + h, c.y + gap + len));
    }

    float y = ui::Px(14);
    ImU32 panel = ImGui::GetColorU32(Hex(0x101116, 0.94f)), border = ImGui::GetColorU32(Hex(0x24272F));
    ImU32 text = ImGui::GetColorU32(Hex(0xE7E9EE)), dim = ImGui::GetColorU32(Hex(0x80869A));

    if (s.overlay.watermark) {
        char clock[16], rest[64];
        std::time_t now = std::time(nullptr);
        std::strftime(clock, sizeof clock, "%H:%M:%S", std::localtime(&now));
        std::snprintf(rest, sizeof rest, "  |  %d fps  |  %s", (int)std::round(ImGui::GetIO().Framerate), clock);
        ImVec2 nameSize = ImGui::CalcTextSize(kName), restSize = ImGui::CalcTextSize(rest);
        float pad = ui::Px(10), x = ui::Px(14);
        float w = nameSize.x + restSize.x + pad * 2, h = nameSize.y + pad * 1.4f;
        dl->AddRectFilled(ImVec2(x, y), ImVec2(x + w, y + h), panel, ui::Px(6));
        dl->AddRect(ImVec2(x, y), ImVec2(x + w, y + h), border, ui::Px(6));
        dl->AddRectFilled(ImVec2(x + ui::Px(6), y), ImVec2(x + w - ui::Px(6), y + std::max(2.0f, ui::Px(2))), ui::Accent());
        float ty = std::round(y + (h - nameSize.y) * 0.5f);
        dl->AddText(ImVec2(x + pad, ty), ui::Accent(), kName);
        dl->AddText(ImVec2(x + pad + nameSize.x, ty), text, rest);
        y += h + ui::Px(10);
    }

    if (s.overlay.keybindList) {
        static const char* kMode[] = {"hold", "toggle", "always"};
        struct Row { const char* name; const char* mode; bool active; };
        std::vector<Row> rows;
        for (auto& f : Features(s))
            if (*f.enabled && f.bind && f.bind->key != ImGuiKey_None)
                rows.push_back({f.name, kMode[(int)f.bind->mode], f.bind->active()});

        float x = ui::Px(14), w = ui::Px(190), pad = ui::Px(10), line = ImGui::GetTextLineHeight() + ui::Px(5);
        float h = pad * 2 + line + std::max<size_t>(rows.size(), 1) * line;
        dl->AddRectFilled(ImVec2(x, y), ImVec2(x + w, y + h), panel, ui::Px(6));
        dl->AddRect(ImVec2(x, y), ImVec2(x + w, y + h), border, ui::Px(6));
        dl->AddText(ui::fontBold, ImGui::GetFontSize(), ImVec2(x + pad, y + pad), text, "Keybinds");
        float ry = y + pad + line;
        if (rows.empty()) dl->AddText(ImVec2(x + pad, ry), dim, "no keyed features on");
        for (auto& r : rows) {
            ImU32 col = r.active ? text : dim;
            if (r.active) dl->AddCircleFilled(ImVec2(x + pad + ui::Px(3), ry + ImGui::GetTextLineHeight() * 0.5f), ui::Px(3), ui::Accent());
            dl->AddText(ImVec2(x + pad + ui::Px(12), ry), col, r.name);
            float mw = ImGui::CalcTextSize(r.mode).x;
            dl->AddText(ImVec2(x + w - pad - mw, ry), r.active ? ui::Accent() : dim, r.mode);
            ry += line;
        }
    }
}

// Small line icons for the sidebar, drawn rather than loaded from an icon font.
static void DrawIcon(ImDrawList* dl, int tab, ImVec2 c, float s, ImU32 col) {
    const float pi = 3.14159265f;
    float th = std::max(1.5f, ui::Px(1.6f));
    switch (tab) {
    case 0: // crosshair
        dl->AddCircle(c, s * 0.36f, col, 0, th);
        dl->AddLine(ImVec2(c.x, c.y - s * 0.6f), ImVec2(c.x, c.y - s * 0.16f), col, th);
        dl->AddLine(ImVec2(c.x, c.y + s * 0.16f), ImVec2(c.x, c.y + s * 0.6f), col, th);
        dl->AddLine(ImVec2(c.x - s * 0.6f, c.y), ImVec2(c.x - s * 0.16f, c.y), col, th);
        dl->AddLine(ImVec2(c.x + s * 0.16f, c.y), ImVec2(c.x + s * 0.6f, c.y), col, th);
        break;
    case 1: // eye
        dl->AddEllipse(c, ImVec2(s * 0.58f, s * 0.34f), col, 0.0f, 0, th);
        dl->AddCircleFilled(c, s * 0.16f, col);
        break;
    case 2: // person
        dl->AddCircle(ImVec2(c.x, c.y - s * 0.22f), s * 0.2f, col, 0, th);
        dl->PathArcTo(ImVec2(c.x, c.y + s * 0.58f), s * 0.42f, pi, 2.0f * pi);
        dl->PathStroke(col, 0, th);
        break;
    default: // gear
        dl->AddCircle(c, s * 0.18f, col, 0, th);
        dl->AddCircle(c, s * 0.4f, col, 0, th);
        for (int i = 0; i < 8; i++) {
            float a = i * pi / 4.0f;
            dl->AddLine(ImVec2(c.x + std::cos(a) * s * 0.4f, c.y + std::sin(a) * s * 0.4f),
                        ImVec2(c.x + std::cos(a) * s * 0.58f, c.y + std::sin(a) * s * 0.58f), col, th * 1.4f);
        }
        break;
    }
}

void Menu::DrawWindow() {
    float dt = ImGui::GetIO().DeltaTime;
    float target = open ? 1.0f : 0.0f;
    anim_ = settings.menu.animations ? anim_ + (target - anim_) * std::min(1.0f, dt * 14.0f) : target;
    if (std::fabs(target - anim_) < 0.005f) anim_ = target;
    if (anim_ <= 0.0f) return;

    const ImGuiStyle& st = ImGui::GetStyle();
    ImGuiIO& io = ImGui::GetIO();
    ImGui::SetNextWindowSize(ImVec2(ui::Px(820), ui::Px(600)), ImGuiCond_Always);
    // Centered at first, and again whenever the scale changes so a bigger menu doesn't run off-screen.
    ImGuiCond place = placedScale_ != settings.menu.scale ? ImGuiCond_Always : ImGuiCond_Once;
    placedScale_    = settings.menu.scale;
    ImGui::SetNextWindowPos(ImVec2(io.DisplaySize.x * 0.5f, io.DisplaySize.y * 0.5f), place, ImVec2(0.5f, 0.5f));
    ImGui::PushStyleVar(ImGuiStyleVar_Alpha, anim_);
    ImGui::PushStyleVar(ImGuiStyleVar_WindowPadding, ImVec2(0, 0));
    ImGuiWindowFlags flags = ImGuiWindowFlags_NoDecoration | ImGuiWindowFlags_NoScrollWithMouse;
    if (!open) flags |= ImGuiWindowFlags_NoInputs; // fading out
    ImGui::Begin("##menu", nullptr, flags);
    ImGui::PopStyleVar();

    ImDrawList* dl = ImGui::GetWindowDrawList();
    ImVec2 wp = ImGui::GetWindowPos(), ws = ImGui::GetWindowSize();
    float sidebar = ui::Px(184);

    // Sidebar
    dl->AddRectFilled(wp, ImVec2(wp.x + sidebar, wp.y + ws.y), ImGui::GetColorU32(Hex(0x101116)), st.WindowRounding, ImDrawFlags_RoundLeft);
    dl->AddLineV(wp.x + sidebar, wp.y, wp.y + ws.y, ImGui::GetColorU32(ImGuiCol_Border));

    ImGui::SetCursorPos(ImVec2(ui::Px(24), ui::Px(22)));
    ImGui::PushFont(ui::fontBold, st.FontSizeBase * 1.75f);
    ImGui::PushStyleColor(ImGuiCol_Text, ImGui::ColorConvertU32ToFloat4(ui::Accent()));
    ImGui::TextUnformatted(kName);
    ImGui::PopStyleColor();
    ImGui::PopFont();
    ImGui::SetCursorPosX(ui::Px(24));
    ImGui::TextDisabled("menu shell");

    ImGui::SetCursorPos(ImVec2(ui::Px(12), ui::Px(110)));
    for (int i = 0; i < kTabCount; i++) {
        ImGui::SetCursorPosX(ui::Px(12));
        ImVec2 p = ImGui::GetCursorScreenPos();
        float w = sidebar - ui::Px(24), h = ui::Px(40);
        ImGui::PushID(i);
        if (ImGui::InvisibleButton("##tab", ImVec2(w, h))) tab = i;
        ImGui::PopID();
        bool hovered = ImGui::IsItemHovered(), selected = tab == i;
        if (selected) {
            dl->AddRectFilled(p, ImVec2(p.x + w, p.y + h), ui::Accent(0.14f), ui::Px(7));
            dl->AddRectFilled(ImVec2(p.x, p.y + ui::Px(11)), ImVec2(p.x + ui::Px(3), p.y + h - ui::Px(11)), ui::Accent(), ui::Px(2));
        } else if (hovered) {
            dl->AddRectFilled(p, ImVec2(p.x + w, p.y + h), ImGui::GetColorU32(Hex(0xFFFFFF, 0.04f)), ui::Px(7));
        }
        ImU32 col = selected ? ImGui::GetColorU32(ImGuiCol_Text) : ImGui::GetColorU32(hovered ? Hex(0xC9CCD6) : Hex(0x80869A));
        DrawIcon(dl, i, ImVec2(p.x + ui::Px(22), p.y + h * 0.5f), ui::Px(16), selected ? ui::Accent() : col);
        dl->AddText(ImVec2(p.x + ui::Px(42), std::round(p.y + (h - ImGui::GetFontSize()) * 0.5f)), col, kTabs[i].name);
        ImGui::Dummy(ImVec2(0, ui::Px(2)));
    }

    ImGui::SetCursorPos(ImVec2(ui::Px(24), ws.y - ui::Px(54)));
    ImGui::TextDisabled("v0.1  \xC2\xB7  imgui %s", IMGUI_VERSION);
    ImGui::SetCursorPosX(ui::Px(24));
    ImGui::TextDisabled("%s toggles", KeyName(settings.menu.toggleKey));

    // Header
    float pad = ui::Px(24);
    ImGui::SetCursorPos(ImVec2(sidebar + pad, ui::Px(20)));
    ImGui::PushFont(ui::fontBold, st.FontSizeBase * 1.3f);
    ImGui::TextUnformatted(kTabs[tab].name);
    ImGui::PopFont();
    ImGui::SetCursorPosX(sidebar + pad);
    ImGui::TextDisabled("%s", kTabs[tab].blurb);

    // Content
    float top = ui::Px(86);
    ImGui::SetCursorPos(ImVec2(sidebar + pad, top));
    ImGui::BeginChild("##content", ImVec2(ws.x - sidebar - pad * 2, ws.y - top - ui::Px(18)), 0, ImGuiWindowFlags_NoBackground);
    ImGui::PushID(tab);
    switch (tab) {
    case 0: TabCombat(); break;
    case 1: TabVisuals(); break;
    case 2: TabPlayer(); break;
    default: TabSettings(); break;
    }
    ImGui::PopID();
    ImGui::EndChild();

    ImGui::End();
    ImGui::PopStyleVar();
}

void Menu::Columns(const std::function<void()>& left, const std::function<void()>& right) {
    float w = std::floor((ImGui::GetContentRegionAvail().x - ImGui::GetStyle().ItemSpacing.x) * 0.5f);
    ImGui::BeginChild("##left", ImVec2(w, 0), 0, ImGuiWindowFlags_NoBackground);
    left();
    ImGui::EndChild();
    ImGui::SameLine();
    ImGui::BeginChild("##right", ImVec2(w, 0), 0, ImGuiWindowFlags_NoBackground);
    right();
    ImGui::EndChild();
}

// ---- tabs ------------------------------------------------------------------------------------

void Menu::TabCombat() {
    auto& a = settings.aim;
    auto& t = settings.trigger;
    auto& r = settings.rcs;
    Columns(
        [&] {
            ui::BeginBox("Aimbot");
            ui::Toggle("Enabled", &a.enabled);
            ui::Trailing("bind", &a.bind);
            static const char* targets[] = {"Head", "Neck", "Chest", "Closest"};
            ui::Combo("Target", &a.target, targets, 4);
            ui::SliderFloat("Field of view", &a.fov, 0.5f, 30.0f, "%.1f\xC2\xB0");
            ui::SliderFloat("Smoothing", &a.smooth, 1.0f, 20.0f, "%.1f");
            ui::SliderInt("Humanize", &a.humanize, 0, 100, "%d%%");
            ui::SliderFloat("Max distance", &a.maxDistance, 10.0f, 500.0f, "%.0f m");
            ui::Toggle("Visible only", &a.visibleOnly);
            ui::Toggle("Team check", &a.teamCheck);
            ui::Toggle("Draw FOV", &a.drawFov);
            ui::Trailing("fov", nullptr, &a.fovColor);
            ui::EndBox();
        },
        [&] {
            ui::BeginBox("Triggerbot");
            ui::Toggle("Enabled", &t.enabled);
            ui::Trailing("bind", &t.bind);
            ui::SliderInt("Delay", &t.delayMs, 0, 250, "%d ms");
            ui::SliderInt("Jitter", &t.jitterMs, 0, 100, "\xC2\xB1%d ms");
            ui::Toggle("Head only", &t.headOnly);
            ui::EndBox();

            ui::BeginBox("Recoil control");
            ui::Toggle("Enabled", &r.enabled);
            ui::SliderInt("Horizontal", &r.horizontal, 0, 100, "%d%%");
            ui::SliderInt("Vertical", &r.vertical, 0, 100, "%d%%");
            ui::SliderInt("Start after", &r.startBullet, 0, 10, "%d shots");
            ui::EndBox();
        });
}

void Menu::TabVisuals() {
    auto& e = settings.esp;
    auto& w = settings.world;
    Columns(
        [&] {
            ui::BeginBox("ESP");
            ui::Toggle("Enabled", &e.enabled);
            ui::Trailing("enemy", nullptr, &e.enemyColor);
            ui::Toggle("Box", &e.box);
            static const char* styles[] = {"Full", "Corners"};
            ui::Combo("Box style", &e.boxStyle, styles, 2);
            ui::Toggle("Fill box", &e.boxFill);
            ui::Toggle("Name", &e.name);
            ui::Toggle("Health bar", &e.health);
            ui::Toggle("Distance", &e.distance);
            ui::Toggle("Weapon", &e.weapon);
            ui::Toggle("Skeleton", &e.skeleton);
            ui::Toggle("Snaplines", &e.snaplines);
            ui::Toggle("Teammates", &e.teammates);
            ui::Trailing("team", nullptr, &e.teamColor);
            ui::SliderFloat("Max distance", &e.maxDistance, 25.0f, 1000.0f, "%.0f m");
            ui::EndBox();
        },
        [&] {
            ui::BeginBox("Preview");
            EspPreview();
            ui::EndBox();

            ui::BeginBox("World");
            ui::Toggle("Fullbright", &w.fullbright);
            ui::Toggle("No flash", &w.noFlash);
            ui::Toggle("No smoke", &w.noSmoke);
            ui::Toggle("Crosshair", &w.crosshair);
            ui::Trailing("cross", nullptr, &w.crosshairColor);
            ui::SliderFloat("Camera FOV", &w.cameraFov, 60.0f, 130.0f, "%.0f\xC2\xB0");
            ui::EndBox();
        });
}

void Menu::TabPlayer() {
    auto& p = settings.player;
    Columns(
        [&] {
            ui::BeginBox("Movement");
            ui::Toggle("Speed", &p.speed);
            ui::Trailing("speed", &p.speedBind);
            ui::SliderFloat("Speed multiplier", &p.speedMul, 1.0f, 5.0f, "%.1fx");
            ui::Toggle("Fly", &p.fly);
            ui::Trailing("fly", &p.flyBind);
            ui::SliderFloat("Fly speed", &p.flySpeed, 1.0f, 50.0f, "%.0f");
            ui::Toggle("Noclip", &p.noclip);
            ui::Trailing("noclip", &p.noclipBind);
            ui::Toggle("Bunny hop", &p.bhop);
            ui::Toggle("Infinite jump", &p.infJump);
            ui::SliderFloat("Jump height", &p.jumpMul, 1.0f, 5.0f, "%.1fx");
            ui::EndBox();
        },
        [&] {
            ui::BeginBox("Character");
            ui::Toggle("God mode", &p.godMode);
            ui::Toggle("Infinite ammo", &p.infAmmo);
            ui::Toggle("No reload", &p.noReload);
            ui::Toggle("No fall damage", &p.noFall);
            ui::EndBox();

            ui::BeginBox("Binds");
            ImGui::PushTextWrapPos(0.0f);
            ImGui::TextDisabled("Click a key box to bind it, Esc to clear. Right click it to pick hold, "
                                "toggle or always. A feature with no key runs whenever it's enabled.");
            ImGui::PopTextWrapPos();
            ui::EndBox();
        });
}

void Menu::TabSettings() {
    auto& m = settings.menu;
    auto& o = settings.overlay;
    Columns(
        [&] {
            ui::BeginBox("Menu");
            ui::KeyRow("Menu key", &m.toggleKey);
            if (m.toggleKey == ImGuiKey_None) m.toggleKey = ImGuiKey_RightShift; // never lock yourself out
            ui::KeyRow("Panic key", &m.panicKey);
            ui::ColorRow("Accent", &m.accent);
            // Rescaling mid-drag would move the slider under the cursor, so it applies on release.
            if (!scaleEditing_) scaleDraft_ = m.scale;
            ui::SliderFloat("UI scale", &scaleDraft_, 0.75f, 1.75f, "%.2fx");
            scaleEditing_ = ImGui::IsItemActive();
            if (ImGui::IsItemDeactivated()) m.scale = std::round(scaleDraft_ * 20.0f) / 20.0f;
            ui::Toggle("Animations", &m.animations);
            ui::EndBox();

            ui::BeginBox("Overlay");
            ui::Toggle("Watermark", &o.watermark);
            ui::Toggle("Keybind list", &o.keybindList);
            ui::Toggle("Notifications", &o.notifications);
            ui::EndBox();
        },
        [&] {
            ui::BeginBox("Configs");
            if (cfgDirty_) {
                cfgList_  = cfg::List();
                cfgDirty_ = false;
            }
            if (ImGui::BeginListBox("##configs", ImVec2(-FLT_MIN, ui::Px(116)))) {
                if (cfgList_.empty()) ImGui::TextDisabled("no saved configs yet");
                for (auto& name : cfgList_) {
                    if (ImGui::Selectable(name.c_str(), name == cfgName_)) std::snprintf(cfgName_, sizeof cfgName_, "%s", name.c_str());
                    if (ImGui::IsItemHovered() && ImGui::IsMouseDoubleClicked(ImGuiMouseButton_Left) && cfg::Load(settings, name))
                        ui::Notify("Loaded \"%s\"", name.c_str());
                }
                ImGui::EndListBox();
            }
            ImGui::SetNextItemWidth(-FLT_MIN);
            ImGui::InputTextWithHint("##name", "config name", cfgName_, sizeof cfgName_);

            std::string name = cfg::Sanitize(cfgName_);
            float bw = std::floor((ImGui::GetContentRegionAvail().x - ImGui::GetStyle().ItemSpacing.x * 2) / 3);
            if (ui::Button("Save", bw)) {
                if (cfg::Save(settings, name)) ui::Notify("Saved \"%s\"", name.c_str());
                else ui::Notify("Couldn't save \"%s\"", cfgName_);
                cfgDirty_ = true;
            }
            ImGui::SameLine();
            if (ui::Button("Load", bw)) {
                if (cfg::Load(settings, name)) ui::Notify("Loaded \"%s\"", name.c_str());
                else ui::Notify("No config called \"%s\"", cfgName_);
            }
            ImGui::SameLine();
            if (ui::Button("Delete", bw, true)) {
                if (cfg::Remove(name)) ui::Notify("Deleted \"%s\"", name.c_str());
                cfgDirty_ = true;
            }
            if (ui::Button("Reset to defaults")) {
                settings = Settings{};
                ui::Notify("Everything back to defaults");
            }
            ImGui::PushTextWrapPos(0.0f);
            ImGui::TextDisabled("\"default\" loads on start. Saved in %s", cfg::Dir().string().c_str());
            ImGui::PopTextWrapPos();
            ui::EndBox();

            ui::BeginBox("Session");
            ImGui::TextDisabled("Target");
            ImGui::SameLine();
            ImGui::TextUnformatted("none, standalone shell");
            if (ui::Button("Unload", -1.0f, true)) exit_ = true;
            ui::EndBox();
        });
}

// A stand-in player drawn with the current ESP settings, so every toggle shows what it does.
void Menu::EspPreview() {
    const auto& e = settings.esp;
    ImDrawList* dl = ImGui::GetWindowDrawList();
    float  w = ImGui::GetContentRegionAvail().x, h = ui::Px(200);
    ImVec2 p = ImGui::GetCursorScreenPos();
    ImGui::Dummy(ImVec2(w, h));
    dl->AddRectFilled(p, ImVec2(p.x + w, p.y + h), ImGui::GetColorU32(Hex(0x0B0C10)), ui::Px(6));

    float top = p.y + ui::Px(32), bottom = p.y + h - ui::Px(46), cx = std::round(p.x + w * 0.5f);
    float fh = bottom - top;
    auto J = [&](float dx, float dy) { return ImVec2(cx + dx * fh, top + dy * fh); };
    // Joints as fractions of body height.
    ImVec2 head = J(0, 0.09f), neck = J(0, 0.19f), chest = J(0, 0.32f), pelvis = J(0, 0.55f);
    ImVec2 shL = J(-0.13f, 0.22f), shR = J(0.13f, 0.22f), elL = J(-0.17f, 0.39f), elR = J(0.17f, 0.39f);
    ImVec2 haL = J(-0.15f, 0.54f), haR = J(0.15f, 0.54f), hiL = J(-0.07f, 0.56f), hiR = J(0.07f, 0.56f);
    ImVec2 knL = J(-0.08f, 0.77f), knR = J(0.08f, 0.77f), ftL = J(-0.09f, 1.0f), ftR = J(0.09f, 1.0f);
    const ImVec2 bones[][2] = {{neck, chest}, {chest, pelvis}, {shL, shR},  {shL, elL}, {elL, haL}, {shR, elR}, {elR, haR},
                               {hiL, hiR},    {hiL, knL},      {knL, ftL},  {hiR, knR}, {knR, ftR}};

    ImU32 body = ImGui::GetColorU32(Hex(0x2A2D37));
    for (auto& b : bones) {
        dl->AddLine(b[0], b[1], body, fh * 0.075f, ImDrawFlags_AALineEnds);
        dl->AddCircleFilled(b[0], fh * 0.0375f, body); // round the joints
        dl->AddCircleFilled(b[1], fh * 0.0375f, body);
    }
    dl->AddCircleFilled(head, fh * 0.075f, body);

    if (!e.enabled) {
        const char* off = "turn ESP on to preview it";
        ImVec2 ts = ImGui::CalcTextSize(off);
        dl->AddText(ImVec2(std::round(cx - ts.x * 0.5f), p.y + h - ts.y - ui::Px(12)), ImGui::GetColorU32(ImGuiCol_TextDisabled), off);
        return;
    }

    ImU32 col = ImGui::GetColorU32(e.enemyColor);
    ImU32 black = ImGui::GetColorU32(Hex(0x000000, 0.85f));
    ImU32 white = ImGui::GetColorU32(Hex(0xF4F5F8));
    ImVec2 a(std::round(cx - fh * 0.27f), std::round(top - ui::Px(6))), b(std::round(cx + fh * 0.27f), std::round(bottom + ui::Px(3)));

    if (e.snaplines) dl->AddLine(ImVec2(cx, p.y + h), ImVec2(cx, b.y), col, std::max(1.0f, ui::Px(1)));
    if (e.skeleton) {
        for (auto& bn : bones) dl->AddLine(bn[0], bn[1], white, std::max(1.0f, ui::Px(1.5f)));
        dl->AddLine(neck, head, white, std::max(1.0f, ui::Px(1.5f)));
    }

    if (e.box) {
        if (e.boxFill) dl->AddRectFilled(a, b, ImGui::GetColorU32(ImVec4(e.enemyColor.x, e.enemyColor.y, e.enemyColor.z, 0.12f)));
        if (e.boxStyle == 0) {
            dl->AddRect(ImVec2(a.x - 1, a.y - 1), ImVec2(b.x + 1, b.y + 1), black, 0, 0, 3.0f);
            dl->AddRect(a, b, col, 0, 0, 1.0f);
        } else {
            float lx = (b.x - a.x) * 0.25f, ly = (b.y - a.y) * 0.18f;
            auto corner = [&](ImVec2 c, float sx, float sy) {
                dl->AddRectFilled(ImVec2(std::min(c.x, c.x + sx * lx) - 1, c.y - 1), ImVec2(std::max(c.x, c.x + sx * lx) + 1, c.y + 2), black);
                dl->AddRectFilled(ImVec2(c.x - 1, std::min(c.y, c.y + sy * ly) - 1), ImVec2(c.x + 2, std::max(c.y, c.y + sy * ly) + 1), black);
                dl->AddRectFilled(ImVec2(std::min(c.x, c.x + sx * lx), c.y), ImVec2(std::max(c.x, c.x + sx * lx), c.y + 1), col);
                dl->AddRectFilled(ImVec2(c.x, std::min(c.y, c.y + sy * ly)), ImVec2(c.x + 1, std::max(c.y, c.y + sy * ly)), col);
            };
            corner(a, 1, 1);
            corner(ImVec2(b.x - 1, a.y), -1, 1);
            corner(ImVec2(a.x, b.y - 1), 1, -1);
            corner(ImVec2(b.x - 1, b.y - 1), -1, -1);
        }
    }

    if (e.health) {
        float hp = 0.55f + 0.4f * std::sin((float)ImGui::GetTime() * 1.3f);
        float x0 = a.x - ui::Px(7), x1 = x0 + std::max(2.0f, ui::Px(3));
        float fill = std::round(b.y - (b.y - a.y) * hp);
        ImVec4 hc(1.0f - hp, 0.25f + 0.65f * hp, 0.3f, 1.0f);
        dl->AddRectFilled(ImVec2(x0 - 1, a.y - 1), ImVec2(x1 + 1, b.y + 1), black);
        dl->AddRectFilled(ImVec2(x0, fill), ImVec2(x1, b.y), ImGui::GetColorU32(hc));
    }

    float lineH = ImGui::GetTextLineHeight();
    if (e.name) {
        const char* name = "player";
        ImVec2 ts = ImGui::CalcTextSize(name);
        ShadowText(dl, ImVec2(cx - ts.x * 0.5f, a.y - ts.y - ui::Px(4)), white, name);
    }
    float below = b.y + ui::Px(4);
    if (e.distance) {
        const char* dist = "42 m";
        ShadowText(dl, ImVec2(cx - ImGui::CalcTextSize(dist).x * 0.5f, below), ImGui::GetColorU32(Hex(0xC9CCD6)), dist);
        below += lineH;
    }
    if (e.weapon) {
        const char* gun = "rifle";
        ShadowText(dl, ImVec2(cx - ImGui::CalcTextSize(gun).x * 0.5f, below), ImGui::GetColorU32(Hex(0xC9CCD6)), gun);
    }
}
