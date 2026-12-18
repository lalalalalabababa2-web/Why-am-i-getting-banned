// Where game code plugs in. Tick runs once a frame after the menu has updated Settings.
#pragma once

#include "config.h"

namespace features {
void Tick(Settings& s, float dt);
}
