// Where game code plugs in. Tick runs once a frame after the menu has updated Settings.
#pragma once

#include "config.h"

namespace game {
void Tick(Settings& s, float dt);
}
