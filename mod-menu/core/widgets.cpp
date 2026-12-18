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
static float  g_scale      = 1.0f; // density x UI scale
static bool   g_animations = true;
static bool   g_notify     = true;

enum class Gesture { None, Pending, Scroll, Slide };
static Gesture g_gesture = Gesture::None;

static ImGuiID g_scrollArmed = 0;    // scroll area the current press started in
static ImGuiID g_flingId     = 0;    // scroll area still coasting after a release
static float   g_fling       = 0.0f; // its speed, pixels per second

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
static ImVec4 DimText() {
    const ImGuiStyle& st = ImGui::GetStyle();
    return Mix(st.Colors[ImGuiCol_TextDisabled], st.Colors[ImGuiCol_Text], 0.45f);
}

// Per-widget eased value, kept in ImGui's state storage under the widget's ID.
static float Anim(ImGuiID id, float target, float speed = 16.0f) {
    float* v = ImGui::GetStateStorage()->GetFloatRef(id, target);
    if (!g_animations) return *v = target;
    *v += (target - *v) * std::min(1.0f, ImGui::GetIO().DeltaTime * speed);
    if (std::fabs(target - *v) < 0.001f) *v = target;
    return *v;
}

static const char* FirstExisting(std::initializer_list<const char*> paths) {
    for (const char* p : paths)
        if (FILE* f = std::fopen(p, "rb")) {
            std::fclose(f);
            return p;
        }
    return nullptr;
}

const char* LoadFonts(float sizeDp) {
    ImGuiIO& io = ImGui::GetIO();
    const char* regular = FirstExisting({"/system/fonts/Roboto-Regular.ttf", "/System/Library/Fonts/Supplemental/Verdana.ttf",
                                         "C:\\Windows\\Fonts\\verdana.ttf", "/usr/share/fonts/truetype/dejavu/DejaVuSans.ttf"});
    const char* bold = FirstExisting({"/system/fonts/Roboto-Bold.ttf", "/System/Library/Fonts/Supplemental/Verdana Bold.ttf",
                                      "C:\\Windows\\Fonts\\verdanab.ttf", "/usr/share/fonts/truetype/dejavu/DejaVuSans-Bold.ttf"});
    fontRegular = regular ? io.Fonts->AddFontFromFileTTF(regular, sizeDp) : nullptr;
    if (!fontRegular) {
        ImFontConfig cfg;
        cfg.SizePixels = sizeDp;
        fontRegular    = io.Fonts->AddFontDefaultVector(&cfg);
        regular        = nullptr;
    }
    // Newer Androids ship Roboto as one variable font, so bold falls back to the regular face.
    fontBold = bold ? io.Fonts->AddFontFromFileTTF(bold, sizeDp) : nullptr;
    if (!fontBold) fontBold = fontRegular;
    return regular;
}

ImU32 Accent(float alpha) { return ImGui::GetColorU32(WithAlpha(g_accent, alpha)); }
float Px(float dp) { return std::round(dp * g_scale); }
bool  Tap(bool pressed) { return pressed && g_gesture != Gesture::Scroll; }
bool  Moved() { return g_gesture == Gesture::Scroll || g_gesture == Gesture::Slide; }

static void ApplyTheme(const ImVec4& accent, float scale) {
    ImGuiStyle st; // fresh, so rescaling never compounds
    st.WindowPadding       = ImVec2(14, 14);
    st.WindowRounding      = 14;
    st.WindowBorderSize    = 1;
    st.ChildRounding       = 10;
    st.ChildBorderSize     = 1;
    st.PopupRounding       = 10;
    st.PopupBorderSize     = 1;
    st.FramePadding        = ImVec2(10, 8);
    st.FrameRounding       = 7;
    st.ItemSpacing         = ImVec2(8, 7);
    st.ItemInnerSpacing    = ImVec2(8, 6);
    st.ScrollbarSize       = 4;
    st.ScrollbarRounding   = 4;
    st.GrabMinSize         = 10;
    st.GrabRounding        = 5;
    st.SelectableTextAlign = ImVec2(0.0f, 0.5f);

    ImVec4* c = st.Colors;
    c[ImGuiCol_Text]                 = Hex(0xE7E9EE);
    c[ImGuiCol_TextDisabled]         = Hex(0x80869A);
    c[ImGuiCol_WindowBg]             = Hex(0x0D0E12, 0.97f);
    c[ImGuiCol_ChildBg]              = Hex(0x121318);
    c[ImGuiCol_PopupBg]              = Hex(0x16181E, 0.98f);
    c[ImGuiCol_Border]               = Hex(0x23262E);
    c[ImGuiCol_BorderShadow]         = Hex(0x000000, 0.0f);
    c[ImGuiCol_FrameBg]              = Hex(0x1B1D24);
    c[ImGuiCol_FrameBgHovered]       = Hex(0x232631);
    c[ImGuiCol_FrameBgActive]        = Hex(0x2C303C);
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

void Sync(const Settings& s, float density) {
    static ImVec4 lastAccent;
    static float  lastScale = -1.0f;
    const ImVec4& a     = s.menu.accent;
    float         scale = density * s.menu.scale;
    if (scale != lastScale || std::memcmp(&a, &lastAccent, sizeof a) != 0) {
        ApplyTheme(a, scale);
        lastAccent = a;
        lastScale  = scale;
    }
    g_accent     = a;
    g_scale      = scale;
    g_animations = s.menu.animations;
    g_notify     = s.overlay.notifications;
}

void BeginFrame() {
    ImGuiIO& io = ImGui::GetIO();
    if (io.MouseClicked[0]) {
        g_gesture = Gesture::Pending;
        g_fling   = 0.0f; // a touch stops a coasting scroll
    } else if (io.MouseDown[0] && g_gesture == Gesture::Pending) {
        float dx = io.MousePos.x - io.MouseClickedPos[0].x, dy = io.MousePos.y - io.MouseClickedPos[0].y;
        float slop = Px(8);
        if (std::fabs(dx) > slop || std::fabs(dy) > slop) g_gesture = std::fabs(dy) > std::fabs(dx) ? Gesture::Scroll : Gesture::Slide;
    } else if (!io.MouseDown[0] && !io.MouseReleased[0]) {
        g_gesture = Gesture::None; // kept through the release frame so widgets can read it
    }
}

// ---- widgets ---------------------------------------------------------------------------------

bool Toggle(const char* label, bool* v) {
    const ImGuiStyle& st = ImGui::GetStyle();
    const char* end = LabelEnd(label);
    float fh = ImGui::GetFrameHeight();
    float h  = std::round(fh * 0.6f);
    float w  = std::round(h * 1.8f);
    ImVec2 p = ImGui::GetCursorScreenPos();

    bool tapped = Tap(ImGui::InvisibleButton(label, ImVec2(w + st.ItemInnerSpacing.x + ImGui::CalcTextSize(label, end).x, fh)));
    if (tapped) *v = !*v;
    bool  hot = ImGui::IsItemHovered() && !Moved();
    float t   = Anim(ImGui::GetItemID(), *v ? 1.0f : 0.0f);

    ImDrawList* dl = ImGui::GetWindowDrawList();
    ImVec2 a(p.x, std::round(p.y + (fh - h) * 0.5f));
    ImVec2 b(a.x + w, a.y + h);
    ImVec4 off = st.Colors[hot ? ImGuiCol_FrameBgActive : ImGuiCol_FrameBg];
    dl->AddRectFilled(a, b, ImGui::GetColorU32(Mix(off, g_accent, t)), h * 0.5f);
    float r = h * 0.5f - std::max(2.0f, h * 0.14f);
    dl->AddCircleFilled(ImVec2(a.x + h * 0.5f + t * (w - h), a.y + h * 0.5f), r,
                        ImGui::GetColorU32(Mix(Hex(0x8A90A0), Hex(0xFFFFFF), t)));

    ImVec4 text = Mix(st.Colors[ImGuiCol_TextDisabled], st.Colors[ImGuiCol_Text], std::max(t, hot ? 0.7f : 0.0f));
    dl->AddText(ImVec2(b.x + st.ItemInnerSpacing.x, p.y + (fh - ImGui::GetFontSize()) * 0.5f), ImGui::GetColorU32(text), label, end);
    return tapped;
}

// A drag only moves the slider once it's mostly sideways; a tap jumps straight to the spot.
template <class T>
static bool SliderImpl(const char* label, T* v, T min, T max, const char* fmt) {
    const ImGuiStyle& st = ImGui::GetStyle();
    const char* end = LabelEnd(label);
    ImGui::PushID(label);

    float  w     = ImGui::GetContentRegionAvail().x;
    float  fs    = ImGui::GetFontSize();
    float  grabR = std::round(fs * 0.4f);
    float  track = std::max(3.0f, std::round(fs * 0.28f));
    ImVec2 p     = ImGui::GetCursorScreenPos();
    float  h     = ImGui::GetTextLineHeight() + st.ItemInnerSpacing.y + grabR * 2.0f + Px(2);

    bool pressed = ImGui::InvisibleButton("##slider", ImVec2(w, h));
    bool active  = ImGui::IsItemActive();
    bool changed = false;
    float x0 = p.x + grabR, x1 = p.x + w - grabR;
    bool sliding = active && g_gesture == Gesture::Slide;
    if ((sliding || (pressed && g_gesture == Gesture::Pending)) && x1 > x0) {
        float t  = std::clamp((ImGui::GetIO().MousePos.x - x0) / (x1 - x0), 0.0f, 1.0f);
        float fv = (float)min + t * (float)(max - min);
        T nv = std::is_integral<T>::value ? (T)std::lround(fv) : (T)fv;
        if (nv != *v) { *v = nv; changed = true; }
    }

    char value[64];
    std::snprintf(value, sizeof value, fmt, *v);
    ImDrawList* dl = ImGui::GetWindowDrawList();
    dl->AddText(p, ImGui::GetColorU32(sliding ? st.Colors[ImGuiCol_Text] : DimText()), label, end);
    float vw = ImGui::CalcTextSize(value).x;
    dl->AddText(ImVec2(p.x + w - vw, p.y), sliding ? Accent() : ImGui::GetColorU32(ImGuiCol_Text), value);

    float t  = std::clamp((float)(*v - min) / (float)(max - min), 0.0f, 1.0f);
    float ty = std::round(p.y + ImGui::GetTextLineHeight() + st.ItemInnerSpacing.y + grabR);
    float gx = x0 + t * (x1 - x0);
    dl->AddRectFilled(ImVec2(p.x, ty - track * 0.5f), ImVec2(p.x + w, ty + track * 0.5f), ImGui::GetColorU32(ImGuiCol_FrameBg), track);
    dl->AddRectFilled(ImVec2(p.x, ty - track * 0.5f), ImVec2(gx, ty + track * 0.5f), Accent(), track);
    float grow = Anim(ImGui::GetID("##grow"), sliding ? 1.0f : 0.0f, 20.0f);
    if (grow > 0.0f) dl->AddCircleFilled(ImVec2(gx, ty), grabR * (1.0f + grow), Accent(0.2f * grow));
    dl->AddCircleFilled(ImVec2(gx, ty), grabR, ImGui::GetColorU32(Hex(0xF4F5F8)));

    ImGui::PopID();
    return changed;
}

bool SliderFloat(const char* label, float* v, float min, float max, const char* fmt) { return SliderImpl(label, v, min, max, fmt); }
bool SliderInt(const char* label, int* v, int min, int max, const char* fmt) { return SliderImpl(label, v, min, max, fmt); }

bool Segmented(const char* label, int* v, const char* const items[], int count) {
    *v = std::clamp(*v, 0, count - 1);
    ImGui::PushID(label);
    ImGui::PushStyleColor(ImGuiCol_Text, DimText());
    ImGui::TextUnformatted(label, LabelEnd(label));
    ImGui::PopStyleColor();

    float  w = ImGui::GetContentRegionAvail().x, h = ImGui::GetFrameHeight();
    ImVec2 p = ImGui::GetCursorScreenPos();
    float  seg = w / count;
    bool changed = false;
    if (Tap(ImGui::InvisibleButton("##seg", ImVec2(w, h)))) {
        int i = std::clamp((int)((ImGui::GetIO().MousePos.x - p.x) / seg), 0, count - 1);
        if (i != *v) { *v = i; changed = true; }
    }
    float t = Anim(ImGui::GetID("##pos"), (float)*v, 18.0f);

    const ImGuiStyle& st = ImGui::GetStyle();
    ImDrawList* dl = ImGui::GetWindowDrawList();
    float in = std::max(2.0f, Px(3));
    dl->AddRectFilled(p, ImVec2(p.x + w, p.y + h), ImGui::GetColorU32(ImGuiCol_FrameBg), st.FrameRounding);
    dl->AddRectFilled(ImVec2(p.x + t * seg + in, p.y + in), ImVec2(p.x + (t + 1) * seg - in, p.y + h - in), Accent(0.9f),
                      std::max(0.0f, st.FrameRounding - in * 0.5f));
    for (int i = 0; i < count; i++) {
        ImVec2 ts = ImGui::CalcTextSize(items[i]);
        ImU32 col = ImGui::GetColorU32(i == *v ? Hex(0xFFFFFF) : DimText());
        dl->AddText(ImVec2(std::round(p.x + seg * (i + 0.5f) - ts.x * 0.5f), std::round(p.y + (h - ts.y) * 0.5f)), col, items[i]);
    }
    ImGui::PopID();
    return changed;
}

bool Button(const char* label, float width, bool danger) {
    const ImGuiStyle& st = ImGui::GetStyle();
    const char* end = LabelEnd(label);
    float  w = width < 0.0f ? ImGui::GetContentRegionAvail().x : width, h = ImGui::GetFrameHeight();
    ImVec2 p = ImGui::GetCursorScreenPos();
    bool tapped = Tap(ImGui::InvisibleButton(label, ImVec2(w, h)));
    bool held   = ImGui::IsItemActive() && !Moved();
    bool hover  = ImGui::IsItemHovered() && !Moved();
    ImVec4 bg = danger ? Hex(held ? 0x7A2A36 : hover ? 0x55222B : 0x3A1A20)
                       : st.Colors[held ? ImGuiCol_FrameBgActive : hover ? ImGuiCol_FrameBgHovered : ImGuiCol_FrameBg];
    ImDrawList* dl = ImGui::GetWindowDrawList();
    dl->AddRectFilled(p, ImVec2(p.x + w, p.y + h), ImGui::GetColorU32(bg), st.FrameRounding);
    ImVec2 ts = ImGui::CalcTextSize(label, end);
    dl->AddText(ImVec2(std::round(p.x + (w - ts.x) * 0.5f), std::round(p.y + (h - ts.y) * 0.5f)),
                ImGui::GetColorU32(danger ? Hex(0xFFB3BD) : st.Colors[ImGuiCol_Text]), label, end);
    return tapped;
}

bool ColorDot(const char* id, ImVec4* c) {
    ImGui::PushID(id);
    float  fh = ImGui::GetFrameHeight();
    float  w  = std::round(fh * 0.9f);
    ImVec2 p  = ImGui::GetCursorScreenPos();
    if (Tap(ImGui::InvisibleButton("##dot", ImVec2(w, fh)))) ImGui::OpenPopup("##picker");
    bool hot = ImGui::IsItemHovered() && !Moved();

    ImDrawList* dl = ImGui::GetWindowDrawList();
    ImVec2 ctr(p.x + w * 0.5f, p.y + fh * 0.5f);
    float  r = std::round(fh * 0.26f);
    dl->AddCircleFilled(ctr, r + std::max(1.5f, Px(2)), hot ? Accent(0.8f) : ImGui::GetColorU32(ImGuiCol_Border));
    dl->AddCircleFilled(ctr, r, ImGui::GetColorU32(ImVec4(c->x, c->y, c->z, 1.0f)));

    bool changed = false;
    if (ImGui::BeginPopup("##picker")) {
        ImGui::SetNextItemWidth(Px(200));
        changed = ImGui::ColorPicker4("##pick", &c->x,
                                      ImGuiColorEditFlags_AlphaBar | ImGuiColorEditFlags_NoSidePreview |
                                          ImGuiColorEditFlags_NoSmallPreview | ImGuiColorEditFlags_NoInputs);
        ImGui::EndPopup();
    }
    ImGui::PopID();
    return changed;
}

static float ChipWidth() { return ImGui::CalcTextSize("HOLD").x + Px(18); }

bool BindChip(const char* id, Bind* b) {
    static const char* kLabel[] = {"BTN", "TAP", "HOLD"};
    int    state = b->onScreen ? 1 + (int)b->mode : 0;
    float  fh = ImGui::GetFrameHeight(), w = ChipWidth(), h = std::round(fh * 0.74f);
    ImVec2 p  = ImGui::GetCursorScreenPos();
    bool changed = false;
    if (Tap(ImGui::InvisibleButton(id, ImVec2(w, fh)))) {
        state       = (state + 1) % 3;
        b->onScreen = state != 0;
        b->mode     = state == 2 ? BindMode::Hold : BindMode::Toggle;
        b->on       = false;
        changed     = true;
    }
    ImDrawList* dl = ImGui::GetWindowDrawList();
    ImVec2 a(p.x, std::round(p.y + (fh - h) * 0.5f)), z(p.x + w, a.y + h);
    if (state == 0) {
        dl->AddRect(a, z, ImGui::GetColorU32(ImGuiCol_Border), h * 0.5f, 0, std::max(1.0f, Px(1)));
    } else {
        dl->AddRectFilled(a, z, Accent(0.2f), h * 0.5f);
        dl->AddRect(a, z, Accent(0.7f), h * 0.5f, 0, std::max(1.0f, Px(1)));
    }
    ImVec2 ts = ImGui::CalcTextSize(kLabel[state]);
    ImU32 col = state == 0 ? ImGui::GetColorU32(ImGuiCol_TextDisabled) : ImGui::GetColorU32(Mix(g_accent, Hex(0xFFFFFF), 0.45f));
    dl->AddText(ImVec2(std::round(p.x + (w - ts.x) * 0.5f), std::round(a.y + (h - ts.y) * 0.5f)), col, kLabel[state]);
    return changed;
}

void Trailing(const char* id, Bind* bind, ImVec4* color) {
    float sp    = ImGui::GetStyle().ItemInnerSpacing.x;
    float dotW  = std::round(ImGui::GetFrameHeight() * 0.9f);
    float total = (bind ? ChipWidth() : 0.0f) + (color ? dotW : 0.0f) + (bind && color ? sp : 0.0f);
    ImGui::SameLine();
    ImGui::SetCursorPosX(ImGui::GetCursorPosX() + std::max(0.0f, ImGui::GetContentRegionAvail().x - total));
    ImGui::PushID(id);
    if (color) {
        ColorDot("##color", color);
        if (bind) ImGui::SameLine(0.0f, sp);
    }
    if (bind) BindChip("##bind", bind);
    ImGui::PopID();
}

void ColorRow(const char* label, ImVec4* c) {
    ImGui::AlignTextToFramePadding();
    ImGui::PushStyleColor(ImGuiCol_Text, DimText());
    ImGui::TextUnformatted(label, LabelEnd(label));
    ImGui::PopStyleColor();
    ImGui::SameLine();
    ImGui::SetCursorPosX(ImGui::GetCursorPosX() + std::max(0.0f, ImGui::GetContentRegionAvail().x - std::round(ImGui::GetFrameHeight() * 0.9f)));
    ColorDot(label, c);
}

bool BeginBox(const char* title) {
    ImGui::PushStyleVar(ImGuiStyleVar_WindowPadding, ImVec2(Px(14), Px(12)));
    ImGui::BeginChild(title, ImVec2(0, 0), ImGuiChildFlags_Borders | ImGuiChildFlags_AutoResizeY, ImGuiWindowFlags_NoScrollWithMouse);
    ImGui::PopStyleVar();
    ImGui::PushFont(fontBold, 0.0f);
    ImGui::TextUnformatted(title, LabelEnd(title));
    ImGui::PopFont();
    ImVec2 min = ImGui::GetItemRectMin(), max = ImGui::GetItemRectMax();
    ImGui::GetWindowDrawList()->AddRectFilled(ImVec2(min.x, max.y + Px(4)), ImVec2(min.x + Px(16), max.y + Px(6)), Accent(), Px(1));
    ImGui::Dummy(ImVec2(0, Px(4)));
    return true;
}

void EndBox() { ImGui::EndChild(); }

void BeginScroll(const char* id, const ImVec2& size) {
    ImGuiID me = ImGui::GetID(id);
    ImGui::BeginChild(id, size, 0, ImGuiWindowFlags_NoBackground);
    ImGuiIO& io = ImGui::GetIO();
    if (io.MouseClicked[0])
        g_scrollArmed = ImGui::IsWindowHovered(ImGuiHoveredFlags_ChildWindows | ImGuiHoveredFlags_AllowWhenBlockedByActiveItem) ? me : 0;

    float dt = std::max(io.DeltaTime, 1e-4f);
    if (g_scrollArmed == me && io.MouseDown[0] && g_gesture == Gesture::Scroll) {
        ImGui::SetScrollY(ImGui::GetScrollY() - io.MouseDelta.y);
        g_fling   = g_fling * 0.5f - io.MouseDelta.y / dt * 0.5f; // smoothed, so a pause before lifting stops it
        g_flingId = me;
    } else if (g_flingId == me && !io.MouseDown[0] && g_fling != 0.0f) {
        float y = ImGui::GetScrollY() + g_fling * dt;
        ImGui::SetScrollY(y);
        g_fling *= std::exp(-dt * (g_animations ? 4.0f : 1000.0f));
        if (std::fabs(g_fling) < Px(30) || y <= 0.0f || y >= ImGui::GetScrollMaxY()) g_fling = 0.0f;
    }
}

void EndScroll() { ImGui::EndChild(); }

// ---- notifications ---------------------------------------------------------------------------

struct Toast {
    std::string text;
    double      start;
};
static std::vector<Toast> g_toasts;

void Reset() {
    g_toasts.clear();
    g_gesture     = Gesture::None;
    g_scrollArmed = g_flingId = 0;
    g_fling       = 0.0f;
}

void Notify(const char* fmt, ...) {
    if (!g_notify) return;
    char buf[256];
    va_list args;
    va_start(args, fmt);
    std::vsnprintf(buf, sizeof buf, fmt, args);
    va_end(args);
    g_toasts.push_back({buf, ImGui::GetTime()});
    if (g_toasts.size() > 4) g_toasts.erase(g_toasts.begin());
}

void DrawNotifications() {
    const float life = 2.4f;
    double now = ImGui::GetTime();
    g_toasts.erase(std::remove_if(g_toasts.begin(), g_toasts.end(), [&](const Toast& t) { return now - t.start > life; }), g_toasts.end());

    ImDrawList* dl = ImGui::GetForegroundDrawList();
    ImVec2 ds = ImGui::GetIO().DisplaySize;
    float  y  = ds.y - Px(28);
    for (int i = (int)g_toasts.size() - 1; i >= 0; i--) {
        const Toast& t = g_toasts[i];
        float age = (float)(now - t.start);
        float in  = g_animations ? std::clamp(age / 0.18f, 0.0f, 1.0f) : 1.0f;
        float out = g_animations ? std::clamp((life - age) / 0.35f, 0.0f, 1.0f) : 1.0f;
        float a   = std::min(in, out);
        ImVec2 ts = ImGui::CalcTextSize(t.text.c_str());
        float  w  = ts.x + Px(36), h = ts.y + Px(18);
        float  x  = std::round((ds.x - w) * 0.5f);
        y -= h - (1.0f - in) * Px(12);
        dl->AddRectFilled(ImVec2(x, y), ImVec2(x + w, y + h), ImGui::GetColorU32(Hex(0x15171D, 0.96f * a)), h * 0.5f);
        dl->AddRect(ImVec2(x, y), ImVec2(x + w, y + h), ImGui::GetColorU32(Hex(0x2A2D37, a)), h * 0.5f);
        dl->AddCircleFilled(ImVec2(x + Px(14), y + h * 0.5f), Px(3), ImGui::GetColorU32(WithAlpha(g_accent, a)));
        dl->AddText(ImVec2(x + Px(24), std::round(y + (h - ts.y) * 0.5f)), ImGui::GetColorU32(Hex(0xE7E9EE, a)), t.text.c_str());
        y -= Px(8);
    }
}

} // namespace ui
