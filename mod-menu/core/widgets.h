// Touch-first widgets and the theme. Sizes come from the font and Px(), so density and UI scale just work.
//
// Every press is classified once it moves past the touch slop: mostly vertical is a scroll,
// mostly horizontal is a slide (sliders), never moving is a tap. Widgets act on taps and slides
// only, so dragging the page never flips a switch or nudges a slider by accident.
#pragma once

#include "config.h"
#include "imgui.h"

namespace ui {

extern ImFont* fontRegular;
extern ImFont* fontBold;

// Picks a system font per platform (Roboto on Android, Verdana on macOS and Windows, DejaVu on
// Linux), falling back to ImGui's built-in one. Returns the regular font's file, or null.
const char* LoadFonts(float sizeDp = 14.0f);
void  Sync(const Settings& s, float density); // before ImGui::NewFrame(): theme, scale, accent
void  BeginFrame();                            // after ImGui::NewFrame(): touch gesture tracking
void  Reset();                                 // after a new ImGui context: drops toasts and gestures
ImU32 Accent(float alpha = 1.0f);
float Px(float dp); // density-independent pixels to pixels, UI scale included
bool  Tap(bool pressed); // the press that just ended was a tap or a slide, not a scroll
bool  Moved();           // the current press has moved past the touch slop

bool Toggle(const char* label, bool* v);
bool SliderFloat(const char* label, float* v, float min, float max, const char* fmt);
bool SliderInt(const char* label, int* v, int min, int max, const char* fmt);
bool Segmented(const char* label, int* v, const char* const items[], int count);
bool Button(const char* label, float width = -1.0f, bool danger = false);
bool ColorDot(const char* id, ImVec4* c);
bool BindChip(const char* id, Bind* b); // tap cycles: no button -> TAP -> HOLD

// Right-aligned extras on the same row as the previous widget.
void Trailing(const char* id, Bind* bind, ImVec4* color = nullptr);
void ColorRow(const char* label, ImVec4* c);

bool BeginBox(const char* title);
void EndBox();
void BeginScroll(const char* id, const ImVec2& size); // drag-to-scroll with fling
void EndScroll();

void Notify(const char* fmt, ...) IM_FMTARGS(1);
void DrawNotifications();

} // namespace ui
