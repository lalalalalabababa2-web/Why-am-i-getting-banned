#include "widgets.h"

#include <algorithm>
#include <cmath>
#include <cstdarg>
#include <cstdio>
#include <cstring>
#include <string>
#include <type_traits>
#include <vector>

namespace ui {

ImFont* fontRegular = nullptr;
ImFont* fontBold    = nullptr;

static ImVec4 g_accent     {0.56f, 0.38f, 0.98f, 1.0f};
static float  g_scale      = 1.0f;
static bool   g_animations = true;
static bool   g_notify     = true;

static ImGuiID g_capture     = 0;  // key button waiting for a key
static int     g_captureSeen = -1; // last frame it was drawn

static ImVec4 Hex(unsigned rgb, float a = 1.0f) {
    return ImVec4(((rgb >> 16) & 255) / 255.0f, ((rgb >> 8) & 255) / 255.0f, (rgb & 255) / 255.0f, a);
}
static ImVec4 Mix(const ImVec4& a, const ImVec4& b, float t) {
    return ImVec4(a.x + (b.x - a.x) * t, a.y + (b.y - a.y) * t, a.z + (b.z - a.z) * t, a.w + (b.w - a.w) * t);
}
static ImVec4 WithAlpha(ImVec4 c, float a) { c.w *= a; return c; }
static const char* LabelEnd(const char* s) {
    const char* e = std::strstr(s, "##");
    return e ? e : s + std::strlen(s);
}

// Per-widget eased value, kept in ImGui's state storage under the widget's ID.
static float Anim(ImGuiID id, float target, float speed = 16.0f) {
    float* v = ImGui::GetStateStorage()->GetFloatRef(id, target);
    if (!g_animations) return *v = target;
    *v += (target - *v) * std::min(1.0f, ImGui::GetIO().DeltaTime * speed);
    if (std::fabs(target - *v) < 0.001f) *v = target;
    return *v;
}

ImU32 Accent(float alpha) { return ImGui::GetColorU32(WithAlpha(g_accent, alpha)); }
float Px(float v) { return std::round(v * g_scale); }
bool  Capturing() { return g_capture != 0; }

static void ApplyTheme(const ImVec4& accent, float scale) {
    ImGuiStyle st; // fresh, so rescaling never compounds
    st.WindowPadding     = ImVec2(14, 14);
    st.WindowRounding    = 10;
    st.WindowBorderSize  = 1;
    st.ChildRounding     = 8;
    st.ChildBorderSize   = 1;
    st.PopupRounding     = 8;
    st.PopupBorderSize   = 1;
    st.FramePadding      = ImVec2(10, 5);
    st.FrameRounding     = 5;
    st.ItemSpacing       = ImVec2(8, 9);
    st.ItemInnerSpacing  = ImVec2(8, 6);
    st.ScrollbarSize     = 6;
    st.ScrollbarRounding = 6;
    st.GrabMinSize       = 8;
    st.GrabRounding      = 4;
    st.SelectableTextAlign = ImVec2(0.0f, 0.5f);

    ImVec4* c = st.Colors;
    c[ImGuiCol_Text]                 = Hex(0xE7E9EE);
    c[ImGuiCol_TextDisabled]         = Hex(0x80869A);
    c[ImGuiCol_WindowBg]             = Hex(0x0D0E12);
    c[ImGuiCol_ChildBg]              = Hex(0x121318);
    c[ImGuiCol_PopupBg]              = Hex(0x16181E, 0.98f);
    c[ImGuiCol_Border]               = Hex(0x23262E);
    c[ImGuiCol_BorderShadow]         = Hex(0x000000, 0.0f);
    c[ImGuiCol_FrameBg]              = Hex(0x1B1D24);
    c[ImGuiCol_FrameBgHovered]       = Hex(0x232631);
    c[ImGuiCol_FrameBgActive]        = Hex(0x282C38);
    c[ImGuiCol_TitleBg]              = Hex(0x0D0E12);
    c[ImGuiCol_TitleBgActive]        = Hex(0x0D0E12);
    c[ImGuiCol_TitleBgCollapsed]     = Hex(0x0D0E12);
    c[ImGuiCol_ScrollbarBg]          = Hex(0x000000, 0.0f);
    c[ImGuiCol_ScrollbarGrab]        = Hex(0x2A2D37);
    c[ImGuiCol_ScrollbarGrabHovered] = Hex(0x363A46);
    c[ImGuiCol_ScrollbarGrabActive]  = accent;
    c[ImGuiCol_CheckMark]            = accent;
    c[ImGuiCol_SliderGrab]           = accent;
    c[ImGuiCol_SliderGrabActive]     = Mix(accent, Hex(0xFFFFFF), 0.25f);
    c[ImGuiCol_Button]               = Hex(0x1B1D24);
    c[ImGuiCol_ButtonHovered]        = Hex(0x252833);
    c[ImGuiCol_ButtonActive]         = WithAlpha(accent, 0.55f);
    c[ImGuiCol_Header]               = WithAlpha(accent, 0.20f);
    c[ImGuiCol_HeaderHovered]        = WithAlpha(accent, 0.28f);
    c[ImGuiCol_HeaderActive]         = WithAlpha(accent, 0.38f);
    c[ImGuiCol_Separator]            = Hex(0x23262E);
    c[ImGuiCol_ResizeGrip]           = Hex(0x000000, 0.0f);
    c[ImGuiCol_ResizeGripHovered]    = Hex(0x000000, 0.0f);
    c[ImGuiCol_ResizeGripActive]     = Hex(0x000000, 0.0f);
    c[ImGuiCol_TextSelectedBg]       = WithAlpha(accent, 0.35f);
    c[ImGuiCol_NavCursor]            = accent;

    st.ScaleAllSizes(scale);
    st.FontScaleMain = scale;
    ImGui::GetStyle() = st;
}

void Sync(const Settings& s) {
    static ImVec4 lastAccent;
    static float  lastScale = -1.0f;
    const ImVec4& a = s.menu.accent;
    if (s.menu.scale != lastScale || std::memcmp(&a, &lastAccent, sizeof a) != 0) {
        ApplyTheme(a, s.menu.scale);
        lastAccent = a;
        lastScale  = s.menu.scale;
    }
    g_accent     = a;
    g_scale      = s.menu.scale;
    g_animations = s.menu.animations;
    g_notify     = s.overlay.notifications;
    // A key button that stopped being drawn (tab switched, menu closed) stops waiting.
    if (g_capture && g_captureSeen < ImGui::GetFrameCount()) g_capture = 0;
}

// ---- widgets ---------------------------------------------------------------------------------

bool Toggle(const char* label, bool* v) {
    const ImGuiStyle& st = ImGui::GetStyle();
    const char* end = LabelEnd(label);
    float fh = ImGui::GetFrameHeight();
    float h  = std::round(fh * 0.62f);
    float w  = std::round(h * 1.8f);
    ImVec2 p = ImGui::GetCursorScreenPos();

    bool pressed = ImGui::InvisibleButton(label, ImVec2(w + st.ItemInnerSpacing.x + ImGui::CalcTextSize(label, end).x, fh));
    if (pressed) *v = !*v;
    bool  hovered = ImGui::IsItemHovered();
    float t       = Anim(ImGui::GetItemID(), *v ? 1.0f : 0.0f);

    ImDrawList* dl = ImGui::GetWindowDrawList();
    ImVec2 a(p.x, std::round(p.y + (fh - h) * 0.5f));
    ImVec2 b(a.x + w, a.y + h);
    ImVec4 off = st.Colors[hovered ? ImGuiCol_FrameBgHovered : ImGuiCol_FrameBg];
    dl->AddRectFilled(a, b, ImGui::GetColorU32(Mix(off, g_accent, t)), h * 0.5f);
    float r = h * 0.5f - std::max(2.0f, h * 0.14f);
    dl->AddCircleFilled(ImVec2(a.x + h * 0.5f + t * (w - h), a.y + h * 0.5f), r,
                        ImGui::GetColorU32(Mix(Hex(0x8A90A0), Hex(0xFFFFFF), t)));

    ImVec4 text = Mix(st.Colors[ImGuiCol_TextDisabled], st.Colors[ImGuiCol_Text], std::max(t, hovered ? 0.7f : 0.0f));
    dl->AddText(ImVec2(b.x + st.ItemInnerSpacing.x, p.y + (fh - ImGui::GetFontSize()) * 0.5f), ImGui::GetColorU32(text), label, end);
    return pressed;
}

template <class T>
static bool SliderImpl(const char* label, T* v, T min, T max, const char* fmt) {
    const ImGuiStyle& st = ImGui::GetStyle();
    const char* end = LabelEnd(label);
    ImGui::PushID(label);

    float  w     = ImGui::GetContentRegionAvail().x;
    float  fs    = ImGui::GetFontSize();
    float  grabR = std::round(fs * 0.36f);
    float  track = std::max(3.0f, std::round(fs * 0.26f));
    ImVec2 p     = ImGui::GetCursorScreenPos();
    float  h     = ImGui::GetTextLineHeight() + st.ItemInnerSpacing.y + grabR * 2.0f;

    ImGui::InvisibleButton("##slider", ImVec2(w, h));
    bool active  = ImGui::IsItemActive();
    bool hovered = ImGui::IsItemHovered();
    bool changed = false;
    float x0 = p.x + grabR, x1 = p.x + w - grabR;
    if (active && x1 > x0) {
        float t  = std::clamp((ImGui::GetIO().MousePos.x - x0) / (x1 - x0), 0.0f, 1.0f);
        float fv = (float)min + t * (float)(max - min);
        T nv = std::is_integral<T>::value ? (T)std::lround(fv) : (T)fv;
        if (nv != *v) { *v = nv; changed = true; }
    }

    char value[64];
    std::snprintf(value, sizeof value, fmt, *v);
    ImDrawList* dl = ImGui::GetWindowDrawList();
    ImVec4 labelCol = (hovered || active) ? st.Colors[ImGuiCol_Text] : Mix(st.Colors[ImGuiCol_TextDisabled], st.Colors[ImGuiCol_Text], 0.45f);
    dl->AddText(p, ImGui::GetColorU32(labelCol), label, end);
    float vw = ImGui::CalcTextSize(value).x;
    dl->AddText(ImVec2(p.x + w - vw, p.y), active ? Accent() : ImGui::GetColorU32(ImGuiCol_Text), value);

    float t  = std::clamp((float)(*v - min) / (float)(max - min), 0.0f, 1.0f);
    float ty = std::round(p.y + ImGui::GetTextLineHeight() + st.ItemInnerSpacing.y + grabR);
    float gx = x0 + t * (x1 - x0);
    dl->AddRectFilled(ImVec2(p.x, ty - track * 0.5f), ImVec2(p.x + w, ty + track * 0.5f), ImGui::GetColorU32(ImGuiCol_FrameBg), track);
    dl->AddRectFilled(ImVec2(p.x, ty - track * 0.5f), ImVec2(gx, ty + track * 0.5f), Accent(), track);
    float grow = Anim(ImGui::GetID("##grow"), active ? 1.0f : hovered ? 0.5f : 0.0f, 20.0f);
    if (grow > 0.0f) dl->AddCircleFilled(ImVec2(gx, ty), grabR * (1.0f + grow * 0.9f), Accent(0.18f * grow));
    dl->AddCircleFilled(ImVec2(gx, ty), grabR, ImGui::GetColorU32(Hex(0xF4F5F8)));

    ImGui::PopID();
    return changed;
}

bool SliderFloat(const char* label, float* v, float min, float max, const char* fmt) { return SliderImpl(label, v, min, max, fmt); }
bool SliderInt(const char* label, int* v, int min, int max, const char* fmt) { return SliderImpl(label, v, min, max, fmt); }

bool Combo(const char* label, int* v, const char* const items[], int count) {
    *v = std::clamp(*v, 0, count - 1);
    const char* end = LabelEnd(label);
    ImGui::PushID(label);
    ImGui::AlignTextToFramePadding();
    ImGui::PushStyleColor(ImGuiCol_Text, Mix(ImGui::GetStyle().Colors[ImGuiCol_TextDisabled], ImGui::GetStyle().Colors[ImGuiCol_Text], 0.45f));
    ImGui::TextUnformatted(label, end);
    ImGui::PopStyleColor();
    ImGui::SameLine();
    float w = std::round(ImGui::GetContentRegionAvail().x * 0.62f);
    ImGui::SetCursorPosX(ImGui::GetCursorPosX() + ImGui::GetContentRegionAvail().x - w);
    ImGui::SetNextItemWidth(w);
    bool changed = false;
    if (ImGui::BeginCombo("##combo", items[*v])) {
        for (int i = 0; i < count; i++) {
            if (ImGui::Selectable(items[i], i == *v)) { *v = i; changed = true; }
            if (i == *v) ImGui::SetItemDefaultFocus();
        }
        ImGui::EndCombo();
    }
    ImGui::PopID();
    return changed;
}

bool Button(const char* label, float width, bool danger) {
    if (danger) {
        ImGui::PushStyleColor(ImGuiCol_Button, Hex(0x3A1A20));
        ImGui::PushStyleColor(ImGuiCol_ButtonHovered, Hex(0x55222B));
        ImGui::PushStyleColor(ImGuiCol_ButtonActive, Hex(0x7A2A36));
    }
    bool pressed = ImGui::Button(label, ImVec2(width < 0.0f ? -FLT_MIN : width, 0.0f));
    if (danger) ImGui::PopStyleColor(3);
    return pressed;
}

bool ColorDot(const char* id, ImVec4* c) {
    ImGui::PushID(id);
    float  fh = ImGui::GetFrameHeight();
    float  w  = std::round(fh * 0.8f);
    ImVec2 p  = ImGui::GetCursorScreenPos();
    if (ImGui::InvisibleButton("##dot", ImVec2(w, fh))) ImGui::OpenPopup("##picker");
    bool hovered = ImGui::IsItemHovered();

    ImDrawList* dl = ImGui::GetWindowDrawList();
    ImVec2 ctr(p.x + w * 0.5f, p.y + fh * 0.5f);
    float  r = std::round(fh * 0.27f);
    dl->AddCircleFilled(ctr, r + std::max(1.5f, Px(2)), hovered ? Accent(0.8f) : ImGui::GetColorU32(ImGuiCol_Border));
    dl->AddCircleFilled(ctr, r, ImGui::GetColorU32(ImVec4(c->x, c->y, c->z, 1.0f)));

    bool changed = false;
    if (ImGui::BeginPopup("##picker")) {
        ImGui::SetNextItemWidth(Px(190));
        changed = ImGui::ColorPicker4("##pick", &c->x,
                                      ImGuiColorEditFlags_AlphaBar | ImGuiColorEditFlags_NoSidePreview |
                                          ImGuiColorEditFlags_NoSmallPreview | ImGuiColorEditFlags_DisplayHex);
        ImGui::EndPopup();
    }
    ImGui::PopID();
    return changed;
}

static float KeyButtonWidth(ImGuiKey key) {
    float text = std::max(ImGui::CalcTextSize(KeyName(key)).x, ImGui::CalcTextSize("...").x);
    return std::max(text + Px(18), std::round(ImGui::GetFrameHeight() * 1.9f));
}

bool KeyButton(const char* id, ImGuiKey* key, BindMode* mode) {
    static const char* kModes[] = {"Hold", "Toggle", "Always"};
    ImGui::PushID(id);
    ImGuiID me        = ImGui::GetID("##key");
    bool    capturing = g_capture == me;
    bool    changed   = false;

    if (capturing) {
        g_captureSeen = ImGui::GetFrameCount();
        if (ImGui::IsKeyPressed(ImGuiKey_Escape, false) || ImGui::IsKeyPressed(ImGuiKey_Backspace, false)) {
            *key = ImGuiKey_None;
            changed = true;
        } else {
            for (int k = ImGuiKey_NamedKey_BEGIN; k < ImGuiKey_NamedKey_END && !changed; k++) {
                if (k >= ImGuiKey_ReservedForModCtrl && k <= ImGuiKey_ReservedForModSuper) continue;
                if (k == ImGuiKey_MouseWheelX || k == ImGuiKey_MouseWheelY) continue;
                bool mouse = k >= ImGuiKey_MouseLeft && k <= ImGuiKey_MouseX2;
                // Mouse buttons bind on release, so the click that lands on this button can't restart it.
                if (mouse ? ImGui::IsKeyReleased((ImGuiKey)k) : ImGui::IsKeyPressed((ImGuiKey)k, false)) {
                    *key = (ImGuiKey)k;
                    changed = true;
                }
            }
        }
        if (changed) g_capture = capturing = 0;
    }

    float  fh = ImGui::GetFrameHeight();
    float  w  = KeyButtonWidth(*key);
    ImVec2 p  = ImGui::GetCursorScreenPos();
    bool clicked = ImGui::InvisibleButton("##key", ImVec2(w, fh));
    bool hovered = ImGui::IsItemHovered();
    if (clicked && !changed) {
        g_capture     = capturing ? 0 : me;
        g_captureSeen = ImGui::GetFrameCount();
        capturing     = g_capture == me;
    }
    if (mode && !capturing && ImGui::IsItemClicked(ImGuiMouseButton_Right)) ImGui::OpenPopup("##mode");
    if (mode && !capturing) ImGui::SetItemTooltip("Click to bind, Esc to clear. Right click: %s", kModes[(int)*mode]);

    ImDrawList* dl = ImGui::GetWindowDrawList();
    float rounding = ImGui::GetStyle().FrameRounding;
    dl->AddRectFilled(p, ImVec2(p.x + w, p.y + fh), ImGui::GetColorU32(hovered ? ImGuiCol_FrameBgHovered : ImGuiCol_FrameBg), rounding);
    if (capturing) dl->AddRect(p, ImVec2(p.x + w, p.y + fh), Accent(0.9f), rounding, 0, std::max(1.0f, Px(1)));
    const char* text = capturing ? "..." : KeyName(*key);
    ImVec2 ts = ImGui::CalcTextSize(text);
    ImU32 col = capturing ? Accent() : ImGui::GetColorU32(*key == ImGuiKey_None ? ImGuiCol_TextDisabled : ImGuiCol_Text);
    dl->AddText(ImVec2(std::round(p.x + (w - ts.x) * 0.5f), std::round(p.y + (fh - ts.y) * 0.5f)), col, text);

    if (mode && ImGui::BeginPopup("##mode")) {
        ImGui::TextDisabled("Mode");
        for (int i = 0; i < 3; i++)
            if (ImGui::Selectable(kModes[i], (int)*mode == i)) { *mode = (BindMode)i; changed = true; }
        ImGui::EndPopup();
    }
    ImGui::PopID();
    return changed;
}

void Trailing(const char* id, Bind* bind, ImVec4* color) {
    float sp    = ImGui::GetStyle().ItemInnerSpacing.x;
    float dotW  = std::round(ImGui::GetFrameHeight() * 0.8f);
    float total = (bind ? KeyButtonWidth(bind->key) : 0.0f) + (color ? dotW : 0.0f) + (bind && color ? sp : 0.0f);
    ImGui::SameLine();
    ImGui::SetCursorPosX(ImGui::GetCursorPosX() + std::max(0.0f, ImGui::GetContentRegionAvail().x - total));
    ImGui::PushID(id);
    if (color) {
        ColorDot("##color", color);
        if (bind) ImGui::SameLine(0.0f, sp);
    }
    if (bind) KeyButton("##bind", &bind->key, &bind->mode);
    ImGui::PopID();
}

static void RowLabel(const char* label) {
    ImGui::AlignTextToFramePadding();
    ImGui::PushStyleColor(ImGuiCol_Text, Mix(ImGui::GetStyle().Colors[ImGuiCol_TextDisabled], ImGui::GetStyle().Colors[ImGuiCol_Text], 0.45f));
    ImGui::TextUnformatted(label, LabelEnd(label));
    ImGui::PopStyleColor();
}

void KeyRow(const char* label, ImGuiKey* key) {
    RowLabel(label);
    ImGui::SameLine();
    ImGui::SetCursorPosX(ImGui::GetCursorPosX() + std::max(0.0f, ImGui::GetContentRegionAvail().x - KeyButtonWidth(*key)));
    KeyButton(label, key, nullptr);
}

void ColorRow(const char* label, ImVec4* c) {
    RowLabel(label);
    ImGui::SameLine();
    ImGui::SetCursorPosX(ImGui::GetCursorPosX() + std::max(0.0f, ImGui::GetContentRegionAvail().x - std::round(ImGui::GetFrameHeight() * 0.8f)));
    ColorDot(label, c);
}

bool BeginBox(const char* title) {
    ImGui::PushStyleVar(ImGuiStyleVar_WindowPadding, ImVec2(Px(14), Px(12)));
    ImGui::BeginChild(title, ImVec2(0, 0), ImGuiChildFlags_Borders | ImGuiChildFlags_AutoResizeY);
    ImGui::PopStyleVar();
    ImGui::PushFont(fontBold, 0.0f);
    ImGui::TextUnformatted(title, LabelEnd(title));
    ImGui::PopFont();
    ImVec2 min = ImGui::GetItemRectMin(), max = ImGui::GetItemRectMax();
    ImGui::GetWindowDrawList()->AddRectFilled(ImVec2(min.x, max.y + Px(4)), ImVec2(min.x + Px(16), max.y + Px(6)), Accent(), Px(1));
    ImGui::Dummy(ImVec2(0, Px(5)));
    return true;
}

void EndBox() { ImGui::EndChild(); }

// ---- notifications ---------------------------------------------------------------------------

struct Toast {
    std::string text;
    double      start;
};
static std::vector<Toast> g_toasts;

void Notify(const char* fmt, ...) {
    if (!g_notify) return;
    char buf[256];
    va_list args;
    va_start(args, fmt);
    std::vsnprintf(buf, sizeof buf, fmt, args);
    va_end(args);
    g_toasts.push_back({buf, ImGui::GetTime()});
    if (g_toasts.size() > 6) g_toasts.erase(g_toasts.begin());
}

void DrawNotifications() {
    const float life = 2.6f;
    double now = ImGui::GetTime();
    g_toasts.erase(std::remove_if(g_toasts.begin(), g_toasts.end(), [&](const Toast& t) { return now - t.start > life; }), g_toasts.end());

    ImDrawList* dl = ImGui::GetForegroundDrawList();
    ImVec2 ds = ImGui::GetIO().DisplaySize;
    float  y  = ds.y - Px(18);
    for (int i = (int)g_toasts.size() - 1; i >= 0; i--) {
        const Toast& t = g_toasts[i];
        float age  = (float)(now - t.start);
        float in   = g_animations ? std::clamp(age / 0.18f, 0.0f, 1.0f) : 1.0f;
        float out  = g_animations ? std::clamp((life - age) / 0.35f, 0.0f, 1.0f) : 1.0f;
        float a    = std::min(in, out);
        ImVec2 ts  = ImGui::CalcTextSize(t.text.c_str());
        float  w   = ts.x + Px(30), h = ts.y + Px(18);
        float  x   = std::round(ds.x - Px(18) - w + (1.0f - in) * Px(40));
        y -= h;
        dl->AddRectFilled(ImVec2(x, y), ImVec2(x + w, y + h), ImGui::GetColorU32(Hex(0x15171D, 0.96f * a)), Px(6));
        dl->AddRect(ImVec2(x, y), ImVec2(x + w, y + h), ImGui::GetColorU32(Hex(0x262933, a)), Px(6));
        dl->AddRectFilled(ImVec2(x + Px(8), y + Px(7)), ImVec2(x + Px(11), y + h - Px(7)), ImGui::GetColorU32(WithAlpha(g_accent, a)), Px(2));
        dl->AddText(ImVec2(x + Px(19), y + Px(9)), ImGui::GetColorU32(Hex(0xE7E9EE, a)), t.text.c_str());
        y -= Px(8);
    }
}

} // namespace ui
