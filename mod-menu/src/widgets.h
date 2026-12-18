// Custom-drawn widgets and the theme. Everything sizes itself from the font, so UI scale just works.
#pragma once

#include "config.h"
#include "imgui.h"

namespace ui {

extern ImFont* fontRegular;
extern ImFont* fontBold;

// Call before ImGui::NewFrame(): pushes accent, scale and animation settings into the theme.
void  Sync(const Settings& s);
ImU32 Accent(float alpha = 1.0f);
float Px(float v); // v pixels at the current UI scale
bool  Capturing(); // a key button is waiting for a key press

bool Toggle(const char* label, bool* v);
bool SliderFloat(const char* label, float* v, float min, float max, const char* fmt);
bool SliderInt(const char* label, int* v, int min, int max, const char* fmt);
bool Combo(const char* label, int* v, const char* const items[], int count);
bool Button(const char* label, float width = -1.0f, bool danger = false);
bool ColorDot(const char* id, ImVec4* c);
// Left click: wait for a key (Esc clears). Right click: hold / toggle / always, when mode is given.
bool KeyButton(const char* id, ImGuiKey* key, BindMode* mode);

// Right-aligned extras on the same row as the previous widget.
void Trailing(const char* id, Bind* bind, ImVec4* color = nullptr);
void KeyRow(const char* label, ImGuiKey* key);
void ColorRow(const char* label, ImVec4* c);

bool BeginBox(const char* title);
void EndBox();

void Notify(const char* fmt, ...) IM_FMTARGS(1);
void DrawNotifications();

} // namespace ui
