#pragma once

#include "config.h"

#include <functional>
#include <string>
#include <vector>

class Menu {
public:
    Settings settings;
    bool     open = true;
    int      tab  = 0;

    void Init();  // loads the "default" config if there is one
    void Frame(); // between ImGui::NewFrame() and ImGui::Render()
    bool WantsExit() const { return exit_; }

private:
    void Hotkeys();
    void DrawScene();
    void DrawOverlay();
    void DrawWindow();
    void Columns(const std::function<void()>& left, const std::function<void()>& right);

    void TabCombat();
    void TabVisuals();
    void TabPlayer();
    void TabSettings();
    void EspPreview();

    float anim_         = 0.0f;
    float placedScale_  = 0.0f;
    bool  exit_         = false;
    float scaleDraft_   = 1.0f;
    bool  scaleEditing_ = false;
    char  cfgName_[33]  = "default";
    bool  cfgDirty_     = true;
    std::vector<std::string> cfgList_;
};
