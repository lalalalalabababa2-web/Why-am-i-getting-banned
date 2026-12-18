#include "config.h"

#include <algorithm>
#include <cctype>
#include <cstdio>
#include <cstdlib>
#include <fstream>
#include <map>
#include <sstream>

static const char* kAppDir     = "nyx-menu";
static const char* kModeName[] = {"hold", "toggle", "always"};

void Bind::update() {
    switch (mode) {
    case BindMode::Hold:   on = key != ImGuiKey_None && ImGui::IsKeyDown(key); break;
    case BindMode::Toggle: if (key != ImGuiKey_None && ImGui::IsKeyPressed(key, false)) on = !on; break;
    case BindMode::Always: on = true; break;
    }
}

std::vector<FeatureRef> Features(Settings& s) {
    return {
        {"Aimbot",          &s.aim.enabled,     &s.aim.bind},
        {"Triggerbot",      &s.trigger.enabled, &s.trigger.bind},
        {"Recoil control",  &s.rcs.enabled,     nullptr},
        {"ESP",             &s.esp.enabled,     nullptr},
        {"Fullbright",      &s.world.fullbright, nullptr},
        {"No flash",        &s.world.noFlash,   nullptr},
        {"No smoke",        &s.world.noSmoke,   nullptr},
        {"Crosshair",       &s.world.crosshair, nullptr},
        {"Speed",           &s.player.speed,    &s.player.speedBind},
        {"Fly",             &s.player.fly,      &s.player.flyBind},
        {"Noclip",          &s.player.noclip,   &s.player.noclipBind},
        {"Bunny hop",       &s.player.bhop,     nullptr},
        {"Infinite jump",   &s.player.infJump,  nullptr},
        {"God mode",        &s.player.godMode,  nullptr},
        {"Infinite ammo",   &s.player.infAmmo,  nullptr},
        {"No reload",       &s.player.noReload, nullptr},
        {"No fall damage",  &s.player.noFall,   nullptr},
    };
}

// ---- keys ------------------------------------------------------------------------------------

const char* KeyName(ImGuiKey key) {
    switch (key) {
    case ImGuiKey_None:        return "None";
    case ImGuiKey_MouseLeft:   return "M1";
    case ImGuiKey_MouseRight:  return "M2";
    case ImGuiKey_MouseMiddle: return "M3";
    case ImGuiKey_MouseX1:     return "M4";
    case ImGuiKey_MouseX2:     return "M5";
    default:                   return ImGui::GetKeyName(key);
    }
}

ImGuiKey KeyFromName(const std::string& name) {
    for (int k = ImGuiKey_NamedKey_BEGIN; k < ImGuiKey_NamedKey_END; k++)
        if (name == KeyName((ImGuiKey)k)) return (ImGuiKey)k;
    return ImGuiKey_None;
}

// ---- serialization ---------------------------------------------------------------------------
// One list of names drives both save and load, so a new setting is one line here.

template <class F>
static void Visit(Settings& s, F&& f) {
    f("aim.enabled", s.aim.enabled);
    f("aim.bind", s.aim.bind);
    f("aim.target", s.aim.target);
    f("aim.fov", s.aim.fov);
    f("aim.smooth", s.aim.smooth);
    f("aim.humanize", s.aim.humanize);
    f("aim.max_distance", s.aim.maxDistance);
    f("aim.visible_only", s.aim.visibleOnly);
    f("aim.team_check", s.aim.teamCheck);
    f("aim.draw_fov", s.aim.drawFov);
    f("aim.fov_color", s.aim.fovColor);

    f("trigger.enabled", s.trigger.enabled);
    f("trigger.bind", s.trigger.bind);
    f("trigger.delay_ms", s.trigger.delayMs);
    f("trigger.jitter_ms", s.trigger.jitterMs);
    f("trigger.head_only", s.trigger.headOnly);

    f("rcs.enabled", s.rcs.enabled);
    f("rcs.horizontal", s.rcs.horizontal);
    f("rcs.vertical", s.rcs.vertical);
    f("rcs.start_bullet", s.rcs.startBullet);

    f("esp.enabled", s.esp.enabled);
    f("esp.box", s.esp.box);
    f("esp.box_style", s.esp.boxStyle);
    f("esp.box_fill", s.esp.boxFill);
    f("esp.name", s.esp.name);
    f("esp.health", s.esp.health);
    f("esp.distance", s.esp.distance);
    f("esp.weapon", s.esp.weapon);
    f("esp.skeleton", s.esp.skeleton);
    f("esp.snaplines", s.esp.snaplines);
    f("esp.teammates", s.esp.teammates);
    f("esp.max_distance", s.esp.maxDistance);
    f("esp.enemy_color", s.esp.enemyColor);
    f("esp.team_color", s.esp.teamColor);

    f("world.fullbright", s.world.fullbright);
    f("world.no_flash", s.world.noFlash);
    f("world.no_smoke", s.world.noSmoke);
    f("world.crosshair", s.world.crosshair);
    f("world.crosshair_color", s.world.crosshairColor);
    f("world.camera_fov", s.world.cameraFov);

    f("player.speed", s.player.speed);
    f("player.speed_bind", s.player.speedBind);
    f("player.speed_mul", s.player.speedMul);
    f("player.fly", s.player.fly);
    f("player.fly_bind", s.player.flyBind);
    f("player.fly_speed", s.player.flySpeed);
    f("player.noclip", s.player.noclip);
    f("player.noclip_bind", s.player.noclipBind);
    f("player.bhop", s.player.bhop);
    f("player.inf_jump", s.player.infJump);
    f("player.jump_mul", s.player.jumpMul);
    f("player.god_mode", s.player.godMode);
    f("player.inf_ammo", s.player.infAmmo);
    f("player.no_reload", s.player.noReload);
    f("player.no_fall", s.player.noFall);

    f("overlay.watermark", s.overlay.watermark);
    f("overlay.keybind_list", s.overlay.keybindList);
    f("overlay.notifications", s.overlay.notifications);

    f("menu.toggle_key", s.menu.toggleKey);
    f("menu.panic_key", s.menu.panicKey);
    f("menu.accent", s.menu.accent);
    f("menu.scale", s.menu.scale);
    f("menu.animations", s.menu.animations);
}

static std::string Str(bool v) { return v ? "1" : "0"; }
static std::string Str(int v) { return std::to_string(v); }
static std::string Str(float v) {
    char b[32];
    std::snprintf(b, sizeof b, "%.6g", v);
    return b;
}
static std::string Str(const ImVec4& c) {
    char b[96];
    std::snprintf(b, sizeof b, "%.4g %.4g %.4g %.4g", c.x, c.y, c.z, c.w);
    return b;
}
static std::string Str(ImGuiKey k) { return KeyName(k); }
static std::string Str(const Bind& b) { return std::string(KeyName(b.key)) + "," + kModeName[(int)b.mode]; }

static void Parse(const std::string& v, bool& o) { o = v == "1" || v == "true"; }
static void Parse(const std::string& v, int& o) { o = std::atoi(v.c_str()); }
static void Parse(const std::string& v, float& o) { o = std::strtof(v.c_str(), nullptr); }
static void Parse(const std::string& v, ImVec4& o) { std::sscanf(v.c_str(), "%f %f %f %f", &o.x, &o.y, &o.z, &o.w); }
static void Parse(const std::string& v, ImGuiKey& o) { o = KeyFromName(v); }
static void Parse(const std::string& v, Bind& o) {
    size_t comma = v.find(',');
    o.key        = KeyFromName(v.substr(0, comma));
    o.mode       = BindMode::Hold;
    if (comma == std::string::npos) return;
    std::string mode = v.substr(comma + 1);
    for (int i = 0; i < 3; i++)
        if (mode == kModeName[i]) o.mode = (BindMode)i;
}

static std::string Trim(const std::string& s) {
    size_t a = s.find_first_not_of(" \t\r");
    size_t b = s.find_last_not_of(" \t\r");
    return a == std::string::npos ? "" : s.substr(a, b - a + 1);
}

namespace cfg {

std::filesystem::path Dir() {
    const char* home = std::getenv("HOME");
#ifdef __APPLE__
    if (home) return std::filesystem::path(home) / "Library" / "Application Support" / kAppDir;
#else
    if (const char* xdg = std::getenv("XDG_CONFIG_HOME"); xdg && *xdg) return std::filesystem::path(xdg) / kAppDir;
    if (home) return std::filesystem::path(home) / ".config" / kAppDir;
#endif
    return std::filesystem::path("configs");
}

static std::filesystem::path PathOf(const std::string& name) { return Dir() / (Sanitize(name) + ".cfg"); }

std::string Sanitize(const std::string& name) {
    std::string out;
    for (char c : name)
        if (std::isalnum((unsigned char)c) || c == '-' || c == '_' || c == ' ') out += c;
    out = Trim(out);
    if (out.size() > 32) out.resize(32);
    return out;
}

std::vector<std::string> List() {
    std::vector<std::string> names;
    std::error_code ec;
    for (auto& e : std::filesystem::directory_iterator(Dir(), ec))
        if (e.is_regular_file() && e.path().extension() == ".cfg") names.push_back(e.path().stem().string());
    std::sort(names.begin(), names.end());
    return names;
}

bool Save(Settings& s, const std::string& name) {
    if (Sanitize(name).empty()) return false;
    std::error_code ec;
    std::filesystem::create_directories(Dir(), ec);
    std::ofstream f(PathOf(name));
    if (!f) return false;
    f << "# nyx menu config\n";
    Visit(s, [&](const char* key, auto& v) { f << key << " = " << Str(v) << "\n"; });
    return (bool)f;
}

bool Load(Settings& s, const std::string& name) {
    std::ifstream f(PathOf(name));
    if (!f) return false;
    std::map<std::string, std::string> kv;
    for (std::string line; std::getline(f, line);) {
        if (line.empty() || line[0] == '#') continue;
        size_t eq = line.find('=');
        if (eq != std::string::npos) kv[Trim(line.substr(0, eq))] = Trim(line.substr(eq + 1));
    }
    Settings fresh; // anything missing from the file falls back to its default
    Visit(fresh, [&](const char* key, auto& v) {
        if (auto it = kv.find(key); it != kv.end()) Parse(it->second, v);
    });
    s = fresh;
    return true;
}

bool Remove(const std::string& name) {
    std::error_code ec;
    return std::filesystem::remove(PathOf(name), ec);
}

} // namespace cfg
