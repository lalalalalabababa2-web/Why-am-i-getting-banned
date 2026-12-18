// nyx menu shell: desktop preview
// Dear ImGui 1.93.1 + GLFW 3.4 + OpenGL 3.2 core, C++17. Runs on macOS (Apple silicon), Linux and Windows.
//
// A phone-sized window (an S24 FE's screen in dp) where the mouse stands in for a finger, so the
// touch menu can be worked on without a phone.
//
//   ./menu               landscape
//   ./menu --portrait    portrait
//   ./menu --selftest    click through every tab, round-trip a config, exit 0 if all good

#include "imgui.h"
#include "imgui_impl_glfw.h"
#include "imgui_impl_opengl3.h"

#include <GLFW/glfw3.h>

#include "game.h"
#include "menu.h"
#include "widgets.h"

#include <cmath>
#include <cstdio>
#include <cstring>

int main(int argc, char** argv) {
    bool selftest = false, portrait = false;
    for (int i = 1; i < argc; i++) {
        selftest |= std::strcmp(argv[i], "--selftest") == 0;
        portrait |= std::strcmp(argv[i], "--portrait") == 0;
    }

    glfwSetErrorCallback([](int code, const char* msg) { std::fprintf(stderr, "glfw %d: %s\n", code, msg); });
    if (!glfwInit()) return 1;
    glfwWindowHint(GLFW_CONTEXT_VERSION_MAJOR, 3);
    glfwWindowHint(GLFW_CONTEXT_VERSION_MINOR, 2);
    glfwWindowHint(GLFW_OPENGL_PROFILE, GLFW_OPENGL_CORE_PROFILE);
    glfwWindowHint(GLFW_OPENGL_FORWARD_COMPAT, GLFW_TRUE); // required on macOS
    const int longSide = 892, shortSide = 412;             // 2340 x 1080 px at 2.625 px per dp
    GLFWwindow* window = glfwCreateWindow(portrait ? shortSide : longSide, portrait ? longSide : shortSide, "nyx", nullptr, nullptr);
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
    const char* font = ui::LoadFonts();
    if (selftest) std::printf("font: %s\n", font ? font : "built-in");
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

        ui::Sync(menu.settings, 1.0f); // window coordinates are already dp; Retina is handled by the backend
        ImGui_ImplOpenGL3_NewFrame();
        ImGui_ImplGlfw_NewFrame();
        ImGui::NewFrame();

        if (selftest) {
            menu.open = frame < 80;
            menu.tab  = (frame / 20) % 4;
            if (frame == 40) menu.settings.esp.enabled = menu.settings.esp.skeleton = true;
            if (frame == 100) {
                Settings s = menu.settings;
                s.aim.fov              = 12.5f;
                s.player.flyBind.mode  = BindMode::Hold;
                s.aim.bind.onScreen    = true;
                s.esp.enemyColor       = ImVec4(0.1f, 0.2f, 0.3f, 0.4f);
                s.menu.bubbleX         = 1.0f;
                Settings back;
                bool ok = cfg::Save(s, "selftest") && cfg::Load(back, "selftest") && back.aim.fov == 12.5f &&
                          back.player.flyBind.onScreen && back.player.flyBind.mode == BindMode::Hold && back.aim.bind.onScreen &&
                          !back.trigger.bind.onScreen && back.menu.bubbleX == 1.0f && std::fabs(back.esp.enemyColor.y - 0.2f) < 1e-3f;
                cfg::Remove("selftest");
                std::printf("frames: %d\nconfig round trip: %s\n", frame, ok ? "ok" : "FAILED");
                result = ok ? 0 : 1;
                glfwSetWindowShouldClose(window, GLFW_TRUE);
            }
            frame++;
        }

        menu.Frame();
        game::Tick(menu.settings, ImGui::GetIO().DeltaTime);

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
