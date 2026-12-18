#include "game.h"

// The shell is attached to nothing, so every branch below is empty on purpose. Each one is
// already gated the way the real feature should be: its switch is on and, if it has a quick
// button on screen, that button is on or held. When there's a target, its code goes in the
// matching branch.
void game::Tick(Settings& s, float dt) {
    (void)dt;

    if (s.aim.enabled && s.aim.bind.active()) {
        // Pick the best target inside s.aim.fov and ease the view toward s.aim.target by s.aim.smooth.
    }
    if (s.trigger.enabled && s.trigger.bind.active()) {
        // Fire when the crosshair is on a target, after s.trigger.delayMs (+/- jitterMs).
    }
    if (s.rcs.enabled) {
        // Counter the weapon's recoil pattern after s.rcs.startBullet shots.
    }
    if (s.player.speed && s.player.speedBind.active()) {
        // Scale the movement speed by s.player.speedMul.
    }
    if (s.player.fly && s.player.flyBind.active()) {
        // Hold the player's vertical velocity, move at s.player.flySpeed.
    }
    if (s.player.noclip && s.player.noclipBind.active()) {
        // Turn off collision.
    }
}
