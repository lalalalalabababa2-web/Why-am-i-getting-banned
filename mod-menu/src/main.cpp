// nyx menu shell
// Dear ImGui 1.93.1 + GLFW 3.4 + OpenGL 3.2 core, C++17. Runs on macOS (Apple silicon), Linux and Windows.
//
//   ./menu              run it
//   ./menu --selftest   click through every tab, round-trip a config, exit 0 if all good

#include "imgui.h"
#include "imgui_impl_glfw.h"
#include "imgui_impl_opengl3.h"

#include <GLFW/glfw3.h>

#include "features.h"
#include "menu.h"
#include "widgets.h"

#include <cmath>
#include <cstdio>
#include <cstring>
#include <filesystem>

static const char* FirstExisting(std::initializer_list<const char*> paths) {
    for (const char* p : paths)
        if (std::filesystem::exists(p)) return p;
    return nullptr;
}

// Verdana where it exists (every Mac and Windows install), DejaVu on Linux, ImGui's built-in font otherwise.
static void LoadFonts(bool verbose) {
    ImGuiIO& io = ImGui::GetIO();
    const float size = 14.0f;
    const char* regular = FirstExisting({"/System/Library/Fonts/Supplemental/Verdana.ttf", "C:\\Windows\\Fonts\\verdana.ttf",
                                         "/usr/share/fonts/truetype/dejavu/DejaVuSans.ttf"});
    const char* bold = FirstExisting({"/System/Library/Fonts/Supplemental/Verdana Bold.ttf", "C:\\Windows\\Fonts\\verdanab.ttf",
                                      "/usr/share/fonts/truetype/dejavu/DejaVuSans-Bold.ttf"});
    if (regular) ui::fontRegular = io.Fonts->AddFontFromFileTTF(regular, size);
    if (!ui::fontRegular) {
        ImFontConfig cfg;
        cfg.SizePixels  = size;
        ui::fontRegular = io.Fonts->AddFontDefaultVector(&cfg);
    }
    if (bold) ui::fontBold = io.Fonts->AddFontFromFileTTF(bold, size);
    if (!ui::fontBold) ui::fontBold = ui::fontRegular;
    if (verbose) std::printf("font: %s\nbold: %s\n", regular ? regular : "built-in", bold ? bold : "same as regular");
}

int main(int argc, char** argv) {
    bool selftest = argc > 1 && std::strcmp(argv[1], "--selftest") == 0;

    glfwSetErrorCallback([](int code, const char* msg) { std::fprintf(stderr, "glfw %d: %s\n", code, msg); });
    if (!glfwInit()) return 1;
    glfwWindowHint(GLFW_CONTEXT_VERSION_MAJOR, 3);
    glfwWindowHint(GLFW_CONTEXT_VERSION_MINOR, 2);
    glfwWindowHint(GLFW_OPENGL_PROFILE, GLFW_OPENGL_CORE_PROFILE);
    glfwWindowHint(GLFW_OPENGL_FORWARD_COMPAT, GLFW_TRUE); // required on macOS
    GLFWwindow* window = glfwCreateWindow(1280, 800, "nyx", nullptr, nullptr);
    if (!window) {
        glfwTerminate();
        return 1;
    }
    glfwMakeContextCurrent(window);
    glfwSwapInterval(1);
    if (selftest) std::printf("gl: %s\n", (const char*)glGetString(GL_VERSION));

    IMGUI_CHECKVERSION();
    ImGui::CreateContext();
    ImGui::GetIO().IniFilename = nullptr; // configs hold everything worth keeping
    LoadFonts(selftest);
    ImGui_ImplGlfw_InitForOpenGL(window, true);
    ImGui_ImplOpenGL3_Init("#version 150");

    Menu menu;
    menu.Init();

    int frame = 0, result = 0;
    while (!glfwWindowShouldClose(window)) {
        glfwPollEvents();
        if (glfwGetWindowAttrib(window, GLFW_ICONIFIED)) {
            ImGui_ImplGlfw_Sleep(10);
            continue;
        }

        ui::Sync(menu.settings);
        ImGui_ImplOpenGL3_NewFrame();
        ImGui_ImplGlfw_NewFrame();
        ImGui::NewFrame();

        if (selftest) {
            menu.open = true;
            menu.tab  = (frame / 20) % 4;
            if (frame == 60) menu.settings.esp.enabled = menu.settings.esp.skeleton = true;
            if (frame == 100) {
                Settings s = menu.settings;
                s.aim.fov             = 12.5f;
                s.player.flyBind.key  = ImGuiKey_G;
                s.player.flyBind.mode = BindMode::Hold;
                s.esp.enemyColor      = ImVec4(0.1f, 0.2f, 0.3f, 0.4f);
                Settings back;
                bool ok = cfg::Save(s, "selftest") && cfg::Load(back, "selftest") && back.aim.fov == 12.5f &&
                          back.player.flyBind.key == ImGuiKey_G && back.player.flyBind.mode == BindMode::Hold &&
                          back.aim.bind.key == ImGuiKey_MouseRight && std::fabs(back.esp.enemyColor.y - 0.2f) < 1e-3f;
                cfg::Remove("selftest");
                std::printf("frames: %d\nconfig round trip: %s\n", frame, ok ? "ok" : "FAILED");
                result = ok ? 0 : 1;
                glfwSetWindowShouldClose(window, GLFW_TRUE);
            }
            frame++;
        }

        menu.Frame();
        features::Tick(menu.settings, ImGui::GetIO().DeltaTime);

        ImGui::Render();
        int w, h;
        glfwGetFramebufferSize(window, &w, &h);
        glViewport(0, 0, w, h);
        glClearColor(0.03f, 0.035f, 0.045f, 1.0f);
        glClear(GL_COLOR_BUFFER_BIT);
        ImGui_ImplOpenGL3_RenderDrawData(ImGui::GetDrawData());
        glfwSwapBuffers(window);

        if (menu.WantsExit()) glfwSetWindowShouldClose(window, GLFW_TRUE);
    }

    ImGui_ImplOpenGL3_Shutdown();
    ImGui_ImplGlfw_Shutdown();
    ImGui::DestroyContext();
    glfwDestroyWindow(window);
    glfwTerminate();
    return result;
}
