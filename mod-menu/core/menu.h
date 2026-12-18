#pragma once

#include "config.h"

#include <functional>

class Menu {
public:
    Settings settings;
    bool     open      = true;
    int      tab       = 0;
    bool     drawScene = true; // the stand-in background; off once drawn inside a game

    void Init();  // loads the "default" config if there is one
    void Frame(); // between ImGui::NewFrame() and ImGui::Render()
    bool Back();  // the Android back button: closes the menu, false if it was already closed
    bool WantsExit() const { return exit_; }
    void Panic(); // every feature off, menu closed

private:
    void DrawScene();
    void DrawOverlay();
    void DrawWindow();
    void DrawBubble();
    void DrawQuickButtons();
    void Columns(const std::function<void()>& left, const std::function<void()>& right);

    void TabCombat();
    void TabVisuals();
    void TabPlayer();
    void TabSettings();
    void EspPreview(float height);

    float  anim_         = 0.0f; // menu fade, 0 closed .. 1 open
    float  bubbleAnim_   = 0.0f;
    bool   compact_      = false;
    bool   exit_         = false;
    float  placedScale_  = 0.0f;
    ImVec2 placedFor_    {0, 0}; // display size the menu was last centred for
    float  scaleDraft_   = 1.0f;
    bool   scaleEditing_ = false;
    int    slot_         = 0;
    bool   slotSaved_[4] = {};
    bool   slotsDirty_   = true;
    ImVec2 bubblePos_    {-1, -1};
    ImVec2 bubbleGrab_   {0, 0};
    bool   bubbleDrag_   = false;
    bool   longPressed_  = false;
};
