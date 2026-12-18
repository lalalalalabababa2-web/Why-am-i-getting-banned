#include "menu.h"

#include "widgets.h"

#include <algorithm>
#include <cmath>
#include <cstdio>
#include <ctime>
#include <vector>

static const char* kName = "nyx"; // shown in the sidebar, bubble and watermark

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
static const char* kSlots[] = {"default", "slot 1", "slot 2", "slot 3"};

static ImVec4 Hex(unsigned rgb, float a = 1.0f) {
    return ImVec4(((rgb >> 16) & 255) / 255.0f, ((rgb >> 8) & 255) / 255.0f, (rgb & 255) / 255.0f, a);
}

// Outlined text, readable over anything (the ESP look).
static void ShadowText(ImDrawList* dl, ImVec2 p, ImU32 col, const char* text) {
    p = ImVec2(std::round(p.x), std::round(p.y));
    dl->AddText(ImVec2(p.x + 1, p.y + 1), ImGui::GetColorU32(Hex(0x000000, 0.85f)), text);
    dl->AddText(p, col, text);
}

static float Ease(float cur, float target, float speed, bool animate) {
    if (!animate) return target;
    cur += (target - cur) * std::min(1.0f, ImGui::GetIO().DeltaTime * speed);
    return std::fabs(target - cur) < 0.005f ? target : cur;
}

void Menu::Init() {
    if (cfg::Load(settings, "default")) ui::Notify("Loaded config \"default\"");
    scaleDraft_ = settings.menu.scale;
}

void Menu::Frame() {
    ui::BeginFrame();
    if (drawScene) DrawScene();
    DrawOverlay();
    DrawWindow();
    DrawQuickButtons();
    DrawBubble();
    ui::DrawNotifications();
}

bool Menu::Back() {
    if (!open) return false;
    open = false;
    return true;
}

void Menu::Panic() {
    for (auto& f : Features(settings)) {
        *f.enabled = false;
        if (f.bind) f.bind->on = false;
    }
    open = false;
    ui::Notify("Panic: everything off");
}

// Stands in for the game until the menu is drawn inside one.
void Menu::DrawScene() {
    ImDrawList* dl = ImGui::GetBackgroundDrawList();
    ImVec2 ds = ImGui::GetIO().DisplaySize;
    ImU32 top = ImGui::GetColorU32(Hex(0x14161D)), bottom = ImGui::GetColorU32(Hex(0x08090C));
    dl->AddRectFilledMultiColor(ImVec2(0, 0), ds, top, top, bottom, bottom);
    float step = ui::Px(40);
    ImU32 grid = ImGui::GetColorU32(Hex(0xFFFFFF, 0.025f));
    for (float x = std::fmod(ds.x * 0.5f, step); x < ds.x; x += step) dl->AddLineV(std::round(x), 0, ds.y, grid);
    for (float y = std::fmod(ds.y * 0.5f, step); y < ds.y; y += step) dl->AddLineH(0, ds.x, std::round(y), grid);

    const char* hint = "game goes here  \xC2\xB7  tap the bubble for the menu";
    ImVec2 ts = ImGui::CalcTextSize(hint);
    dl->AddText(ImVec2(std::round((ds.x - ts.x) * 0.5f), std::round(ds.y * 0.5f + ui::Px(60))), ImGui::GetColorU32(Hex(0xFFFFFF, 0.22f)), hint);
}

void Menu::DrawOverlay() {
    Settings& s = settings;
    ImDrawList* dl = ImGui::GetBackgroundDrawList();
    ImVec2 ds = ImGui::GetIO().DisplaySize;
    ImVec2 c(std::round(ds.x * 0.5f), std::round(ds.y * 0.5f));

    // Aim FOV circle: the angle's share of the camera's half-FOV, projected onto half the screen width.
    if (s.aim.enabled && s.aim.drawFov && s.aim.bind.active()) {
        const float deg = 3.14159265f / 180.0f;
        float r = std::tan(s.aim.fov * 0.5f * deg) / std::tan(s.world.cameraFov * 0.5f * deg) * ds.x * 0.5f;
        dl->AddCircle(c, r, ImGui::GetColorU32(s.aim.fovColor), 0, std::max(1.0f, ui::Px(1.5f)));
    }

    if (s.world.crosshair) {
        float gap = ui::Px(4), len = ui::Px(7), h = std::max(1.0f, ui::Px(1));
        ImU32 col = ImGui::GetColorU32(s.world.crosshairColor), outline = ImGui::GetColorU32(Hex(0x000000, 0.8f));
        auto bar = [&](ImVec2 a, ImVec2 b) {
            dl->AddRectFilled(ImVec2(a.x - 1, a.y - 1), ImVec2(b.x + 1, b.y + 1), outline);
            dl->AddRectFilled(a, b, col);
        };
        bar(ImVec2(c.x - gap - len, c.y - h), ImVec2(c.x - gap, c.y + h));
        bar(ImVec2(c.x + gap, c.y - h), ImVec2(c.x + gap + len, c.y + h));
        bar(ImVec2(c.x - h, c.y - gap - len), ImVec2(c.x + h, c.y - gap));
        bar(ImVec2(c.x - h, c.y + gap), ImVec2(c.x + h, c.y + gap + len));
    }

    // The watermark sits where the open menu's header does, so it fades out as the menu fades in.
    float wmAlpha = 1.0f - anim_;
    if (s.overlay.watermark && wmAlpha > 0.01f) {
        char clock[16], rest[64];
        std::time_t now = std::time(nullptr);
        std::strftime(clock, sizeof clock, "%H:%M", std::localtime(&now));
        std::snprintf(rest, sizeof rest, "  |  %d fps  |  %s", (int)std::round(ImGui::GetIO().Framerate), clock);
        ImVec2 nameSize = ImGui::CalcTextSize(kName), restSize = ImGui::CalcTextSize(rest);
        float pad = ui::Px(12), w = nameSize.x + restSize.x + pad * 2, h = nameSize.y + ui::Px(12);
        float x = std::round((ds.x - w) * 0.5f), y = ui::Px(8);
        dl->AddRectFilled(ImVec2(x, y), ImVec2(x + w, y + h), ImGui::GetColorU32(Hex(0x101116, 0.9f * wmAlpha)), h * 0.5f);
        dl->AddRect(ImVec2(x, y), ImVec2(x + w, y + h), ImGui::GetColorU32(Hex(0x24272F, wmAlpha)), h * 0.5f);
        float ty = std::round(y + (h - nameSize.y) * 0.5f);
        dl->AddText(ImVec2(x + pad, ty), ui::Accent(wmAlpha), kName);
        dl->AddText(ImVec2(x + pad + nameSize.x, ty), ImGui::GetColorU32(Hex(0xE7E9EE, wmAlpha)), rest);
    }
}

// Small line icons for the tabs, drawn rather than loaded from an icon font.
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
    anim_ = Ease(anim_, open ? 1.0f : 0.0f, 14.0f, settings.menu.animations);
    if (anim_ <= 0.0f) return;

    const ImGuiStyle& st = ImGui::GetStyle();
    ImGuiIO& io = ImGui::GetIO();
    ImVec2 ds = io.DisplaySize;
    float  margin = ui::Px(8);
    ImVec2 size(std::min(ui::Px(780), ds.x - margin * 2), std::min(ui::Px(470), ds.y - margin * 2));
    compact_ = size.x < ui::Px(600);

    // Centered at first, and again after a rotation or a scale change.
    bool replace = placedScale_ != settings.menu.scale || placedFor_.x != ds.x || placedFor_.y != ds.y;
    placedScale_ = settings.menu.scale;
    placedFor_   = ds;
    ImGui::SetNextWindowSize(size, ImGuiCond_Always);
    ImGui::SetNextWindowPos(ImVec2(ds.x * 0.5f, ds.y * 0.5f), replace ? ImGuiCond_Always : ImGuiCond_Once, ImVec2(0.5f, 0.5f));
    ImGui::PushStyleVar(ImGuiStyleVar_Alpha, anim_);
    ImGui::PushStyleVar(ImGuiStyleVar_WindowPadding, ImVec2(0, 0));
    ImGuiWindowFlags flags = ImGuiWindowFlags_NoDecoration | ImGuiWindowFlags_NoMove | ImGuiWindowFlags_NoSavedSettings;
    if (!open) flags |= ImGuiWindowFlags_NoInputs; // fading out
    ImGui::Begin("##menu", nullptr, flags);
    ImGui::PopStyleVar();

    ImDrawList* dl = ImGui::GetWindowDrawList();
    ImVec2 wp = ImGui::GetWindowPos(), ws = ImGui::GetWindowSize();
    float sidebar = compact_ ? ui::Px(60) : ui::Px(168);

    // Sidebar: names and icons when there's room, icons alone in portrait.
    dl->AddRectFilled(wp, ImVec2(wp.x + sidebar, wp.y + ws.y), ImGui::GetColorU32(Hex(0x101116)), st.WindowRounding, ImDrawFlags_RoundLeft);
    dl->AddLineV(wp.x + sidebar, wp.y, wp.y + ws.y, ImGui::GetColorU32(ImGuiCol_Border));
    float y = ui::Px(14);
    if (!compact_) {
        ImGui::SetCursorPos(ImVec2(ui::Px(20), ui::Px(14)));
        ImGui::PushFont(ui::fontBold, st.FontSizeBase * 1.6f);
        ImGui::PushStyleColor(ImGuiCol_Text, ImGui::ColorConvertU32ToFloat4(ui::Accent()));
        ImGui::TextUnformatted(kName);
        ImGui::PopStyleColor();
        ImGui::PopFont();
        ImGui::SetCursorPosX(ui::Px(20));
        ImGui::TextDisabled("menu shell");
        y = ui::Px(82);
    }
    for (int i = 0; i < kTabCount; i++) {
        float w = sidebar - ui::Px(16), h = compact_ ? ui::Px(48) : ui::Px(42);
        ImGui::SetCursorPos(ImVec2(ui::Px(8), y));
        ImVec2 p = ImGui::GetCursorScreenPos();
        ImGui::PushID(i);
        if (ui::Tap(ImGui::InvisibleButton("##tab", ImVec2(w, h)))) tab = i;
        ImGui::PopID();
        bool hot = ImGui::IsItemHovered() && !ui::Moved(), selected = tab == i;
        if (selected) {
            dl->AddRectFilled(p, ImVec2(p.x + w, p.y + h), ui::Accent(0.15f), ui::Px(9));
            dl->AddRectFilled(ImVec2(p.x, p.y + ui::Px(12)), ImVec2(p.x + ui::Px(3), p.y + h - ui::Px(12)), ui::Accent(), ui::Px(2));
        } else if (hot) {
            dl->AddRectFilled(p, ImVec2(p.x + w, p.y + h), ImGui::GetColorU32(Hex(0xFFFFFF, 0.05f)), ui::Px(9));
        }
        ImU32 col = ImGui::GetColorU32(selected ? Hex(0xE7E9EE) : hot ? Hex(0xC9CCD6) : Hex(0x80869A));
        float iconX = compact_ ? p.x + w * 0.5f : p.x + ui::Px(22);
        DrawIcon(dl, i, ImVec2(iconX, p.y + h * 0.5f), ui::Px(18), selected ? ui::Accent() : col);
        if (!compact_) dl->AddText(ImVec2(p.x + ui::Px(44), std::round(p.y + (h - ImGui::GetFontSize()) * 0.5f)), col, kTabs[i].name);
        y += h + ui::Px(4);
    }
    if (!compact_) {
        ImGui::SetCursorPos(ImVec2(ui::Px(20), ws.y - ui::Px(30)));
        ImGui::TextDisabled("v0.2  \xC2\xB7  imgui %s", IMGUI_VERSION);
    }

    // Header: drag it to move the menu, X folds it into the bubble.
    float pad = ui::Px(16), header = ui::Px(58), close = ui::Px(36);
    ImGui::SetCursorPos(ImVec2(sidebar, 0));
    ImGui::InvisibleButton("##drag", ImVec2(std::max(1.0f, ws.x - sidebar - close - pad * 1.5f), header));
    if (ImGui::IsItemActive() && ui::Moved()) {
        ImVec2 np(std::clamp(wp.x + io.MouseDelta.x, 0.0f, std::max(0.0f, ds.x - ws.x)),
                  std::clamp(wp.y + io.MouseDelta.y, 0.0f, std::max(0.0f, ds.y - ws.y)));
        ImGui::SetWindowPos(np);
    }
    ImFont* bold = ui::fontBold;
    float titleSize = ImGui::GetFontSize() * 1.25f;
    dl->AddText(bold, titleSize, ImVec2(wp.x + sidebar + pad, wp.y + ui::Px(10)), ImGui::GetColorU32(ImGuiCol_Text), kTabs[tab].name);
    dl->AddText(ImVec2(wp.x + sidebar + pad, wp.y + ui::Px(14) + titleSize), ImGui::GetColorU32(ImGuiCol_TextDisabled), kTabs[tab].blurb);

    ImGui::SetCursorPos(ImVec2(ws.x - pad - close, (header - close) * 0.5f));
    ImVec2 cp = ImGui::GetCursorScreenPos();
    if (ui::Tap(ImGui::InvisibleButton("##close", ImVec2(close, close)))) open = false;
    bool closeHot = ImGui::IsItemActive() && !ui::Moved();
    ImVec2 cc(cp.x + close * 0.5f, cp.y + close * 0.5f);
    dl->AddCircleFilled(cc, close * 0.5f, ImGui::GetColorU32(closeHot ? ImGuiCol_FrameBgActive : ImGuiCol_FrameBg));
    float xr = close * 0.17f, th = std::max(1.5f, ui::Px(1.8f));
    ImU32 xc = ImGui::GetColorU32(Hex(0xC9CCD6));
    dl->AddLine(ImVec2(cc.x - xr, cc.y - xr), ImVec2(cc.x + xr, cc.y + xr), xc, th);
    dl->AddLine(ImVec2(cc.x - xr, cc.y + xr), ImVec2(cc.x + xr, cc.y - xr), xc, th);

    // Content: one scrolling page per tab.
    ImGui::SetCursorPos(ImVec2(sidebar + ui::Px(12), header));
    ui::BeginScroll("##content", ImVec2(ws.x - sidebar - ui::Px(24), ws.y - header - ui::Px(10)));
    ImGui::PushID(tab);
    switch (tab) {
    case 0: TabCombat(); break;
    case 1: TabVisuals(); break;
    case 2: TabPlayer(); break;
    default: TabSettings(); break;
    }
    ImGui::PopID();
    ImGui::Dummy(ImVec2(0, ui::Px(6)));
    ui::EndScroll();

    ImGui::End();
    ImGui::PopStyleVar();
}

// The floating button the menu folds into: tap opens, drag moves (it snaps to the nearest side),
// a long press is the panic button.
void Menu::DrawBubble() {
    bubbleAnim_ = Ease(bubbleAnim_, open ? 0.0f : 1.0f, 14.0f, settings.menu.animations);
    if (bubbleAnim_ <= 0.0f) return;

    ImGuiIO& io = ImGui::GetIO();
    ImVec2 ds = io.DisplaySize;
    float  r = ui::Px(26), m = ui::Px(10), d = r * 2.0f;
    const float holdTime = 0.8f;
    ImVec2 home(m + std::clamp(settings.menu.bubbleX, 0.0f, 1.0f) * std::max(0.0f, ds.x - d - m * 2),
                std::clamp(settings.menu.bubbleY * ds.y, m, std::max(m, ds.y - d - m)));
    if (bubblePos_.x < 0) bubblePos_ = home;
    if (!bubbleDrag_) {
        bubblePos_.x = Ease(bubblePos_.x, home.x, 16.0f, settings.menu.animations);
        bubblePos_.y = Ease(bubblePos_.y, home.y, 16.0f, settings.menu.animations);
    }

    ImGui::SetNextWindowPos(bubblePos_, ImGuiCond_Always);
    ImGui::SetNextWindowSize(ImVec2(d, d), ImGuiCond_Always);
    ImGui::PushStyleVar(ImGuiStyleVar_WindowPadding, ImVec2(0, 0));
    ImGui::PushStyleVar(ImGuiStyleVar_WindowBorderSize, 0.0f);
    ImGui::PushStyleVar(ImGuiStyleVar_Alpha, bubbleAnim_);
    ImGuiWindowFlags flags = ImGuiWindowFlags_NoDecoration | ImGuiWindowFlags_NoBackground | ImGuiWindowFlags_NoMove |
                             ImGuiWindowFlags_NoSavedSettings | ImGuiWindowFlags_NoFocusOnAppearing | ImGuiWindowFlags_NoNav;
    if (open) flags |= ImGuiWindowFlags_NoInputs;
    ImGui::Begin("##bubble", nullptr, flags);

    bool pressed = ImGui::InvisibleButton("##b", ImVec2(d, d));
    bool active  = ImGui::IsItemActive();
    if (ImGui::IsItemActivated()) bubbleGrab_ = ImVec2(io.MousePos.x - bubblePos_.x, io.MousePos.y - bubblePos_.y);
    if (active && ui::Moved()) {
        bubbleDrag_ = true;
        bubblePos_  = ImVec2(std::clamp(io.MousePos.x - bubbleGrab_.x, 0.0f, ds.x - d), std::clamp(io.MousePos.y - bubbleGrab_.y, 0.0f, ds.y - d));
    }
    if (bubbleDrag_ && !active) {
        bubbleDrag_ = false;
        settings.menu.bubbleX = bubblePos_.x + r < ds.x * 0.5f ? 0.0f : 1.0f;
        settings.menu.bubbleY = bubblePos_.y / std::max(1.0f, ds.y);
    }
    float held = active && !ui::Moved() ? io.MouseDownDuration[0] / holdTime : 0.0f;
    if (held >= 1.0f && !longPressed_) {
        longPressed_ = true;
        Panic();
    }
    if (pressed && !ui::Moved() && !longPressed_) open = true;
    if (!active && !pressed) longPressed_ = false;

    ImDrawList* dl = ImGui::GetWindowDrawList();
    ImVec2 c(bubblePos_.x + r, bubblePos_.y + r);
    float  rr = r - ui::Px(2);
    dl->AddCircleFilled(c, rr, ImGui::GetColorU32(Hex(0x15171D, 0.94f)));
    dl->AddCircle(c, rr, ui::Accent(0.9f), 0, std::max(1.5f, ui::Px(2)));
    if (held > 0.15f && !longPressed_) { // the panic ring fills while you hold
        const float pi = 3.14159265f;
        dl->PathArcTo(c, rr + ui::Px(4), -pi * 0.5f, -pi * 0.5f + 2.0f * pi * std::min(held, 1.0f));
        dl->PathStroke(ImGui::GetColorU32(Hex(0xFF5A6E)), 0, std::max(2.0f, ui::Px(3)));
    }
    ImVec2 ts = ui::fontBold->CalcTextSizeA(ImGui::GetFontSize(), FLT_MAX, 0.0f, kName);
    dl->AddText(ui::fontBold, ImGui::GetFontSize(), ImVec2(std::round(c.x - ts.x * 0.5f), std::round(c.y - ts.y * 0.5f)), ui::Accent(), kName);

    ImGui::End();
    ImGui::PopStyleVar(3);
}

// Features given an on-screen button get it here, on the edge of the screen while the menu is shut.
void Menu::DrawQuickButtons() {
    if (!settings.overlay.quickButtons || anim_ > 0.0f) return;
    std::vector<FeatureRef> list;
    for (auto& f : Features(settings))
        if (*f.enabled && f.bind && f.bind->onScreen) list.push_back(f);
    if (list.empty()) return;

    ImVec2 ds = ImGui::GetIO().DisplaySize;
    float w = 0.0f, h = ui::Px(40), gap = ui::Px(8);
    for (auto& f : list) w = std::max(w, ImGui::CalcTextSize(f.name).x);
    w += ui::Px(32);
    float total = list.size() * h + (list.size() - 1) * gap;
    float x = settings.overlay.quickSide == 1 ? ds.x - w - ui::Px(12) : ui::Px(12);

    ImGui::SetNextWindowPos(ImVec2(x, std::round((ds.y - total) * 0.5f)), ImGuiCond_Always);
    ImGui::SetNextWindowSize(ImVec2(w, total), ImGuiCond_Always);
    ImGui::PushStyleVar(ImGuiStyleVar_WindowPadding, ImVec2(0, 0));
    ImGui::PushStyleVar(ImGuiStyleVar_WindowBorderSize, 0.0f);
    ImGui::Begin("##quick", nullptr,
                 ImGuiWindowFlags_NoDecoration | ImGuiWindowFlags_NoBackground | ImGuiWindowFlags_NoMove |
                     ImGuiWindowFlags_NoSavedSettings | ImGuiWindowFlags_NoFocusOnAppearing | ImGuiWindowFlags_NoNav);
    ImDrawList* dl = ImGui::GetWindowDrawList();
    for (size_t i = 0; i < list.size(); i++) {
        FeatureRef& f = list[i];
        ImGui::SetCursorPos(ImVec2(0, i * (h + gap)));
        ImVec2 p = ImGui::GetCursorScreenPos();
        ImGui::PushID((int)i);
        bool pressed = ImGui::InvisibleButton("##q", ImVec2(w, h));
        ImGui::PopID();
        if (f.bind->mode == BindMode::Hold) {
            f.bind->on = ImGui::IsItemActive();
        } else if (pressed && !ui::Moved()) {
            f.bind->on = !f.bind->on;
            ui::Notify("%s: %s", f.name, f.bind->on ? "on" : "off");
        }
        bool on = f.bind->on;
        dl->AddRectFilled(p, ImVec2(p.x + w, p.y + h), on ? ui::Accent(0.92f) : ImGui::GetColorU32(Hex(0x101116, 0.85f)), h * 0.5f);
        dl->AddRect(p, ImVec2(p.x + w, p.y + h), on ? ui::Accent() : ImGui::GetColorU32(Hex(0x2A2D37)), h * 0.5f);
        ImVec2 ts = ImGui::CalcTextSize(f.name);
        dl->AddText(ImVec2(std::round(p.x + (w - ts.x) * 0.5f), std::round(p.y + (h - ts.y) * 0.5f)),
                    ImGui::GetColorU32(on ? Hex(0xFFFFFF) : Hex(0xC9CCD6)), f.name);
    }
    ImGui::End();
    ImGui::PopStyleVar(2);
}

// Two columns side by side when there's room, one after the other in portrait.
void Menu::Columns(const std::function<void()>& left, const std::function<void()>& right) {
    if (compact_) {
        left();
        right();
        return;
    }
    ImGui::PushStyleVar(ImGuiStyleVar_CellPadding, ImVec2(ui::Px(4), 0));
    if (ImGui::BeginTable("##cols", 2, ImGuiTableFlags_SizingStretchSame)) {
        ImGui::TableNextColumn();
        left();
        ImGui::TableNextColumn();
        right();
        ImGui::EndTable();
    }
    ImGui::PopStyleVar();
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
            static const char* targets[] = {"Head", "Neck", "Chest", "Nearest"};
            ui::Segmented("Target", &a.target, targets, 4);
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
            ui::Segmented("Box style", &e.boxStyle, styles, 2);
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
            EspPreview(ui::Px(180));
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

            ui::BeginBox("Quick buttons");
            ImGui::PushTextWrapPos(0.0f);
            ImGui::TextDisabled("BTN gives a feature its own button on the edge of the screen, so you can "
                                "switch it mid-game with the menu shut. Tap it once for TAP (on and off), "
                                "again for HOLD (on while your finger's on it), again to remove it.");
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
            ui::ColorRow("Accent", &m.accent);
            // Rescaling mid-drag would move the slider under your finger, so it applies on release.
            if (!scaleEditing_) scaleDraft_ = m.scale;
            ui::SliderFloat("UI scale", &scaleDraft_, 0.75f, 1.5f, "%.2fx");
            scaleEditing_ = ImGui::IsItemActive();
            if (ImGui::IsItemDeactivated()) m.scale = std::round(scaleDraft_ * 20.0f) / 20.0f;
            ui::Toggle("Animations", &m.animations);
            ui::EndBox();

            ui::BeginBox("Overlay");
            ui::Toggle("Watermark", &o.watermark);
            ui::Toggle("Quick buttons", &o.quickButtons);
            static const char* sides[] = {"Left edge", "Right edge"};
            ui::Segmented("Quick button side", &o.quickSide, sides, 2);
            ui::Toggle("Notifications", &o.notifications);
            ui::EndBox();
        },
        [&] {
            ui::BeginBox("Configs");
            if (slotsDirty_) {
                for (int i = 0; i < 4; i++) slotSaved_[i] = cfg::Exists(kSlots[i]);
                slotsDirty_ = false;
            }
            const ImGuiStyle& st = ImGui::GetStyle();
            ImDrawList* dl = ImGui::GetWindowDrawList();
            for (int i = 0; i < 4; i++) {
                float  w = ImGui::GetContentRegionAvail().x, h = ImGui::GetFrameHeight();
                ImVec2 p = ImGui::GetCursorScreenPos();
                ImGui::PushID(i);
                if (ui::Tap(ImGui::InvisibleButton("##slot", ImVec2(w, h)))) slot_ = i;
                ImGui::PopID();
                bool sel = slot_ == i;
                dl->AddRectFilled(p, ImVec2(p.x + w, p.y + h), sel ? ui::Accent(0.16f) : ImGui::GetColorU32(ImGuiCol_FrameBg), st.FrameRounding);
                if (sel) dl->AddRect(p, ImVec2(p.x + w, p.y + h), ui::Accent(0.7f), st.FrameRounding);
                float ty = std::round(p.y + (h - ImGui::GetFontSize()) * 0.5f);
                dl->AddText(ImVec2(p.x + ui::Px(12), ty), ImGui::GetColorU32(ImGuiCol_Text), kSlots[i]);
                const char* status = slotSaved_[i] ? (i == 0 ? "saved, loads on start" : "saved") : "empty";
                float sw = ImGui::CalcTextSize(status).x;
                dl->AddText(ImVec2(p.x + w - ui::Px(12) - sw, ty), ImGui::GetColorU32(ImGuiCol_TextDisabled), status);
            }
            float bw = std::floor((ImGui::GetContentRegionAvail().x - st.ItemSpacing.x * 2) / 3);
            const char* name = kSlots[slot_];
            if (ui::Button("Save", bw)) {
                ui::Notify(cfg::Save(settings, name) ? "Saved \"%s\"" : "Couldn't save \"%s\"", name);
                slotsDirty_ = true;
            }
            ImGui::SameLine();
            if (ui::Button("Load", bw)) ui::Notify(cfg::Load(settings, name) ? "Loaded \"%s\"" : "\"%s\" is empty", name);
            ImGui::SameLine();
            if (ui::Button("Clear", bw, true)) {
                if (cfg::Remove(name)) ui::Notify("Cleared \"%s\"", name);
                slotsDirty_ = true;
            }
            if (ui::Button("Reset everything to defaults")) {
                settings = Settings{};
                ui::Notify("Everything back to defaults");
            }
            ui::EndBox();

            ui::BeginBox("Session");
            ImGui::TextDisabled("Target");
            ImGui::SameLine();
            ImGui::TextUnformatted("none, standalone shell");
            ImGui::PushTextWrapPos(0.0f);
            ImGui::TextDisabled("Long-press the bubble to panic from anywhere.");
            ImGui::PopTextWrapPos();
            if (ui::Button("Panic: everything off", -1.0f, true)) Panic();
            if (ui::Button("Close app")) exit_ = true;
            ui::EndBox();
        });
}

// A stand-in player drawn with the current ESP settings, so every toggle shows what it does.
void Menu::EspPreview(float h) {
    const auto& e = settings.esp;
    ImDrawList* dl = ImGui::GetWindowDrawList();
    float  w = ImGui::GetContentRegionAvail().x;
    ImVec2 p = ImGui::GetCursorScreenPos();
    ImGui::Dummy(ImVec2(w, h));
    dl->AddRectFilled(p, ImVec2(p.x + w, p.y + h), ImGui::GetColorU32(Hex(0x0B0C10)), ui::Px(8));

    float lineH = ImGui::GetTextLineHeight();
    float top = p.y + lineH + ui::Px(12), bottom = p.y + h - lineH * 2 - ui::Px(10), cx = std::round(p.x + w * 0.5f);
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
        dl->AddText(ImVec2(std::round(cx - ts.x * 0.5f), p.y + h - ts.y - ui::Px(10)), ImGui::GetColorU32(ImGuiCol_TextDisabled), off);
        return;
    }

    ImU32 col = ImGui::GetColorU32(e.enemyColor);
    ImU32 black = ImGui::GetColorU32(Hex(0x000000, 0.85f));
    ImU32 white = ImGui::GetColorU32(Hex(0xF4F5F8));
    float t1 = std::max(1.0f, ui::Px(1));
    ImVec2 a(std::round(cx - fh * 0.27f), std::round(top - ui::Px(5))), b(std::round(cx + fh * 0.27f), std::round(bottom + ui::Px(3)));

    if (e.snaplines) dl->AddLine(ImVec2(cx, p.y + h), ImVec2(cx, b.y), col, t1);
    if (e.skeleton) {
        for (auto& bn : bones) dl->AddLine(bn[0], bn[1], white, std::max(1.0f, ui::Px(1.5f)));
        dl->AddLine(neck, head, white, std::max(1.0f, ui::Px(1.5f)));
    }

    if (e.box) {
        if (e.boxFill) dl->AddRectFilled(a, b, ImGui::GetColorU32(ImVec4(e.enemyColor.x, e.enemyColor.y, e.enemyColor.z, 0.12f)));
        if (e.boxStyle == 0) {
            dl->AddRect(ImVec2(a.x - t1, a.y - t1), ImVec2(b.x + t1, b.y + t1), black, 0, 0, t1 * 3.0f);
            dl->AddRect(a, b, col, 0, 0, t1);
        } else {
            float lx = (b.x - a.x) * 0.25f, ly = (b.y - a.y) * 0.18f;
            auto corner = [&](ImVec2 c, float sx, float sy) {
                ImVec2 h0(std::min(c.x, c.x + sx * lx), c.y), h1(std::max(c.x, c.x + sx * lx), c.y + t1);
                ImVec2 v0(c.x, std::min(c.y, c.y + sy * ly)), v1(c.x + t1, std::max(c.y, c.y + sy * ly));
                dl->AddRectFilled(ImVec2(h0.x - t1, h0.y - t1), ImVec2(h1.x + t1, h1.y + t1), black);
                dl->AddRectFilled(ImVec2(v0.x - t1, v0.y - t1), ImVec2(v1.x + t1, v1.y + t1), black);
                dl->AddRectFilled(h0, h1, col);
                dl->AddRectFilled(v0, v1, col);
            };
            corner(a, 1, 1);
            corner(ImVec2(b.x - t1, a.y), -1, 1);
            corner(ImVec2(a.x, b.y - t1), 1, -1);
            corner(ImVec2(b.x - t1, b.y - t1), -1, -1);
        }
    }

    if (e.health) {
        float hp = 0.55f + 0.4f * std::sin((float)ImGui::GetTime() * 1.3f);
        float x0 = a.x - ui::Px(7), x1 = x0 + std::max(2.0f, ui::Px(3));
        float fill = std::round(b.y - (b.y - a.y) * hp);
        dl->AddRectFilled(ImVec2(x0 - t1, a.y - t1), ImVec2(x1 + t1, b.y + t1), black);
        dl->AddRectFilled(ImVec2(x0, fill), ImVec2(x1, b.y), ImGui::GetColorU32(ImVec4(1.0f - hp, 0.25f + 0.65f * hp, 0.3f, 1.0f)));
    }

    if (e.name) {
        const char* name = "player";
        ImVec2 ts = ImGui::CalcTextSize(name);
        ShadowText(dl, ImVec2(cx - ts.x * 0.5f, a.y - ts.y - ui::Px(3)), white, name);
    }
    float below = b.y + ui::Px(3);
    ImU32 info = ImGui::GetColorU32(Hex(0xC9CCD6));
    if (e.distance) {
        const char* dist = "42 m";
        ShadowText(dl, ImVec2(cx - ImGui::CalcTextSize(dist).x * 0.5f, below), info, dist);
        below += lineH;
    }
    if (e.weapon) {
        const char* gun = "rifle";
        ShadowText(dl, ImVec2(cx - ImGui::CalcTextSize(gun).x * 0.5f, below), info, gun);
    }
}
