// Every value the menu edits lives in Settings. The menu writes it; feature code reads it.
#pragma once

#include "imgui.h"

#include <filesystem>
#include <string>
#include <vector>

enum class BindMode : int { Toggle, Hold };

// A feature can get its own button on screen, to switch it mid-game without opening the menu.
struct Bind {
    bool     onScreen = false;
    BindMode mode     = BindMode::Toggle;
    bool     on       = false; // runtime state, never saved

    // Without a button, an enabled feature is simply on.
    bool active() const { return !onScreen || on; }
};

struct Settings {
    struct {
        bool   enabled     = false;
        Bind   bind        {false, BindMode::Hold};
        int    target      = 0; // 0 head, 1 neck, 2 chest, 3 closest
        float  fov         = 6.0f;   // degrees
        float  smooth      = 5.0f;
        int    humanize    = 35;     // %
        float  maxDistance = 250.0f; // m
        bool   visibleOnly = true;
        bool   teamCheck   = true;
        bool   drawFov     = true;
        ImVec4 fovColor    {1.0f, 1.0f, 1.0f, 0.35f};
    } aim;

    struct {
        bool enabled  = false;
        Bind bind     {false, BindMode::Hold};
        int  delayMs  = 35;
        int  jitterMs = 15;
        bool headOnly = false;
    } trigger;

    struct {
        bool enabled     = false;
        int  horizontal  = 80; // %
        int  vertical    = 100;
        int  startBullet = 2;
    } rcs;

    struct {
        bool   enabled     = false;
        bool   box         = true;
        int    boxStyle    = 0; // 0 full, 1 corners
        bool   boxFill     = false;
        bool   name        = true;
        bool   health      = true;
        bool   distance    = true;
        bool   weapon      = false;
        bool   skeleton    = false;
        bool   snaplines   = false;
        bool   teammates   = false;
        float  maxDistance = 300.0f;
        ImVec4 enemyColor  {0.96f, 0.33f, 0.40f, 1.0f};
        ImVec4 teamColor   {0.35f, 0.65f, 1.00f, 1.0f};
    } esp;

    struct {
        bool   fullbright     = false;
        bool   noFlash        = false;
        bool   noSmoke        = false;
        bool   crosshair      = false;
        ImVec4 crosshairColor {0.30f, 1.00f, 0.55f, 1.0f};
        float  cameraFov      = 90.0f; // the game's FOV, used to size the aim circle
    } world;

    struct {
        bool  speed      = false;
        Bind  speedBind  {false, BindMode::Toggle};
        float speedMul   = 1.5f;
        bool  fly        = false;
        Bind  flyBind    {true, BindMode::Toggle};
        float flySpeed   = 10.0f;
        bool  noclip     = false;
        Bind  noclipBind {true, BindMode::Toggle};
        bool  bhop       = false;
        bool  infJump    = false;
        float jumpMul    = 1.0f;
        bool  godMode    = false;
        bool  infAmmo    = false;
        bool  noReload   = false;
        bool  noFall     = false;
    } player;

    struct {
        bool watermark     = true;
        bool quickButtons  = true;
        int  quickSide     = 1; // 0 left edge, 1 right edge
        bool notifications = true;
    } overlay;

    struct {
        ImVec4 accent     {0.56f, 0.38f, 0.98f, 1.0f};
        float  scale      = 1.0f;
        bool   animations = true;
        float  bubbleX    = 0.0f;  // 0 left edge, 1 right edge
        float  bubbleY    = 0.25f; // fraction of the screen height
    } menu;
};

// The features that have an on switch, for quick buttons, panic and notifications.
struct FeatureRef {
    const char* name;
    bool*       enabled;
    Bind*       bind; // null when the feature can't have a quick button
};
std::vector<FeatureRef> Features(Settings& s);

namespace cfg {
void                  SetDir(const std::filesystem::path& dir); // Android: the app's data folder
std::filesystem::path Dir();
bool                  Exists(const std::string& name);
bool                  Save(Settings& s, const std::string& name);
bool                  Load(Settings& s, const std::string& name);
bool                  Remove(const std::string& name);
} // namespace cfg
