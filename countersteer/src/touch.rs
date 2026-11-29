//! Phone controls and the pause menu.
//!
//! Landscape layout: drag anywhere on the left half to steer (analog, like a
//! virtual wheel); gas, brake and handbrake on the right; shift buttons when
//! the gearbox is manual; pause in the top-right corner. Multi-touch, so you
//! can steer, hold gas and pull the handbrake at once. Sliding a thumb from
//! gas onto the handbrake keeps the throttle pinned until you let go, which
//! is how a clutch-kick drift works with only two thumbs.
//!
//! On desktop, COUNTERSTEER_TOUCH=1 shows the same controls and lets the
//! mouse act as a finger, for testing.

use bevy::prelude::*;
use bevy::window::PrimaryWindow;

use crate::audio::{CarAudio, is_muted};
use crate::camera::ChaseCam;
use crate::car_view::{PAINTS, Paint};
use crate::quality::Quality;
use crate::{Action, Actions, Demo, Help, Menu, MOBILE, PlayerCar, Tuning, assist_label};

#[derive(Resource)]
pub struct TouchMode {
    pub enabled: bool,
    mouse: bool,
}

impl TouchMode {
    pub fn at_start() -> Self {
        let env = std::env::var_os("COUNTERSTEER_TOUCH").is_some();
        Self { enabled: MOBILE || env, mouse: env && !MOBILE }
    }
}

/// A screen region as fractions of the window: x0, y0, x1, y1 (y down).
#[derive(Clone, Copy)]
struct Zone(f32, f32, f32, f32);

impl Zone {
    fn has(&self, p: Vec2, size: Vec2) -> bool {
        let (x, y) = (p.x / size.x, p.y / size.y);
        x >= self.0 && x <= self.2 && y >= self.1 && y <= self.3
    }
    /// The same region as an absolutely positioned UI node (viewport units,
    /// so it lines up with the hit test whatever the UI scale).
    fn node(&self) -> Node {
        Node {
            position_type: PositionType::Absolute,
            left: Val::Vw(self.0 * 100.0),
            top: Val::Vh(self.1 * 100.0),
            width: Val::Vw((self.2 - self.0) * 100.0),
            height: Val::Vh((self.3 - self.1) * 100.0),
            justify_content: JustifyContent::Center,
            align_items: AlignItems::Center,
            border: UiRect::all(Val::Px(2.0)),
            ..default()
        }
    }
}

const STEER: Zone = Zone(0.0, 0.2, 0.5, 1.0);
const GAS: Zone = Zone(0.865, 0.42, 0.985, 0.95);
const BRAKE: Zone = Zone(0.735, 0.6, 0.85, 0.95);
const HANDBRAKE: Zone = Zone(0.735, 0.34, 0.85, 0.56);
const SHIFT_UP: Zone = Zone(0.865, 0.24, 0.985, 0.38);
const SHIFT_DOWN: Zone = Zone(0.735, 0.2, 0.85, 0.31);
const PAUSE: Zone = Zone(0.925, 0.025, 0.985, 0.13);
/// Drag distance for full lock, as a fraction of the screen width.
const STEER_RANGE: f32 = 0.1;
/// How long after touching gas the handbrake still counts as "throttle pinned".
const LATCH: f32 = 0.4;

#[derive(Resource, Default)]
pub struct TouchState {
    steer_id: Option<u64>,
    origin: Vec2,
    current: Vec2,
    gas: bool,
    brake: bool,
    handbrake: bool,
    last_gas: f32,
    latched: bool,
}

#[derive(Component, Clone, Copy, PartialEq, Eq)]
pub enum Pad {
    Gas,
    Brake,
    Handbrake,
    ShiftUp,
    ShiftDown,
    Pause,
}

#[derive(Component)]
pub struct SteerBase;

#[derive(Component)]
pub struct SteerKnob;

#[derive(Component)]
pub struct SteerHint;

#[derive(Component)]
pub struct MenuRoot;

#[derive(Component)]
pub struct MenuButton(pub Action);

#[derive(Component)]
pub struct MenuLabel(Action);

pub fn spawn_touch_ui(mut commands: Commands, mode: Res<TouchMode>) {
    spawn_menu(&mut commands);
    if !mode.enabled {
        return;
    }
    let pads = [
        (GAS, Pad::Gas, "GAS", Color::srgba(0.3, 1.0, 0.45, 1.0)),
        (BRAKE, Pad::Brake, "BRAKE", Color::srgba(1.0, 0.35, 0.3, 1.0)),
        (HANDBRAKE, Pad::Handbrake, "HAND\nBRAKE", Color::srgba(1.0, 0.65, 0.15, 1.0)),
        (SHIFT_UP, Pad::ShiftUp, "+", Color::WHITE),
        (SHIFT_DOWN, Pad::ShiftDown, "-", Color::WHITE),
        (PAUSE, Pad::Pause, "II", Color::WHITE),
    ];
    for (zone, pad, label, tint) in pads {
        commands
            .spawn((
                zone.node(),
                BackgroundColor(Color::srgba(1.0, 1.0, 1.0, 0.14)),
                BorderColor(tint.with_alpha(0.55)),
                BorderRadius::all(Val::Px(16.0)),
                pad,
            ))
            .with_children(|p| {
                p.spawn((
                    Text::new(label),
                    TextFont { font_size: if label.len() <= 2 { 30.0 } else { 18.0 }, ..default() },
                    TextColor(tint.with_alpha(0.9)),
                    TextLayout::new_with_justify(JustifyText::Center),
                ));
            });
    }
    let ring = |size: f32| Node {
        position_type: PositionType::Absolute,
        width: Val::Px(size),
        height: Val::Px(size),
        border: UiRect::all(Val::Px(3.0)),
        ..default()
    };
    commands.spawn((
        ring(140.0),
        BorderColor(Color::srgba(1.0, 1.0, 1.0, 0.35)),
        BorderRadius::all(Val::Percent(50.0)),
        Visibility::Hidden,
        SteerBase,
    ));
    commands.spawn((
        ring(64.0),
        BackgroundColor(Color::srgba(1.0, 1.0, 1.0, 0.4)),
        BorderColor(Color::srgba(1.0, 1.0, 1.0, 0.7)),
        BorderRadius::all(Val::Percent(50.0)),
        Visibility::Hidden,
        SteerKnob,
    ));
    commands.spawn((
        Node { position_type: PositionType::Absolute, left: Val::Vw(8.0), bottom: Val::Vh(8.0), ..default() },
        Text::new("<   drag to steer   >"),
        TextFont { font_size: 18.0, ..default() },
        TextColor(Color::srgba(1.0, 1.0, 1.0, 0.4)),
        SteerHint,
    ));
}

fn spawn_menu(commands: &mut Commands) {
    let mut buttons = vec![
        Action::Menu,
        Action::Camera,
        Action::Paint,
        Action::Repair,
        Action::Reset,
        Action::Autopilot,
        Action::Gearbox,
        Action::Assist,
        Action::Abs,
        Action::Tcs,
        Action::Quality,
        Action::Mute,
        Action::Help,
    ];
    if !MOBILE {
        buttons.push(Action::Quit);
    }
    commands
        .spawn((
            Node {
                position_type: PositionType::Absolute,
                width: Val::Percent(100.0),
                height: Val::Percent(100.0),
                justify_content: JustifyContent::Center,
                align_items: AlignItems::Center,
                ..default()
            },
            BackgroundColor(Color::srgba(0.0, 0.0, 0.0, 0.55)),
            GlobalZIndex(10),
            Visibility::Hidden,
            MenuRoot,
        ))
        .with_children(|root| {
            root.spawn((
                Node {
                    flex_direction: FlexDirection::Column,
                    align_items: AlignItems::Center,
                    padding: UiRect::all(Val::Px(18.0)),
                    row_gap: Val::Px(10.0),
                    ..default()
                },
                BackgroundColor(Color::srgba(0.05, 0.06, 0.08, 0.92)),
                BorderRadius::all(Val::Px(14.0)),
            ))
            .with_children(|panel| {
                panel.spawn((Text::new("PAUSED"), TextFont { font_size: 28.0, ..default() }, TextColor(crate::hud::ORANGE)));
                panel
                    .spawn(Node {
                        flex_direction: FlexDirection::Row,
                        flex_wrap: FlexWrap::Wrap,
                        justify_content: JustifyContent::Center,
                        width: Val::Px(3.0 * 236.0),
                        column_gap: Val::Px(8.0),
                        row_gap: Val::Px(8.0),
                        ..default()
                    })
                    .with_children(|grid| {
                        for action in buttons {
                            grid.spawn((
                                Button,
                                Node {
                                    width: Val::Px(226.0),
                                    height: Val::Px(54.0),
                                    justify_content: JustifyContent::Center,
                                    align_items: AlignItems::Center,
                                    ..default()
                                },
                                BackgroundColor(Color::srgba(1.0, 1.0, 1.0, 0.1)),
                                BorderRadius::all(Val::Px(10.0)),
                                MenuButton(action),
                            ))
                            .with_children(|b| {
                                b.spawn((Text::new(""), TextFont { font_size: 18.0, ..default() }, TextColor(Color::WHITE), MenuLabel(action)));
                            });
                        }
                    });
            });
        });
}

/// Read fingers (and the mouse in test mode) into the car's controls.
#[allow(clippy::too_many_arguments)]
pub fn touch_input(
    time: Res<Time<Real>>,
    mode: Res<TouchMode>,
    windows: Query<&Window, With<PrimaryWindow>>,
    touches: Res<Touches>,
    mouse: Res<ButtonInput<MouseButton>>,
    tuning: Res<Tuning>,
    menu: Res<Menu>,
    mut state: ResMut<TouchState>,
    mut car: ResMut<PlayerCar>,
    mut actions: ResMut<Actions>,
    mut help: ResMut<Help>,
) {
    if !mode.enabled {
        return;
    }
    let Ok(window) = windows.single() else { return };
    let size = Vec2::new(window.width(), window.height());
    let mut fingers: Vec<(u64, Vec2, bool)> = touches.iter().map(|t| (t.id(), t.position(), touches.just_pressed(t.id()))).collect();
    if mode.mouse && mouse.pressed(MouseButton::Left) {
        if let Some(p) = window.cursor_position() {
            fingers.push((u64::MAX, p, mouse.just_pressed(MouseButton::Left)));
        }
    }
    let tapped = |zone: Zone| fingers.iter().any(|(_, p, new)| *new && zone.has(*p, size));
    let held = |zone: Zone| fingers.iter().any(|(_, p, _)| zone.has(*p, size));

    // The first tap just dismisses the help card.
    if help.open && fingers.iter().any(|f| f.2) {
        help.open = false;
        help.auto_close = None;
        return;
    }
    if tapped(PAUSE) {
        actions.0.push(Action::Menu);
        return;
    }
    if menu.open {
        *state = TouchState { last_gas: state.last_gas, ..default() };
        return;
    }

    // Steering: the first finger down on the left half owns the wheel.
    if let Some(id) = state.steer_id {
        match fingers.iter().find(|f| f.0 == id) {
            Some(f) => state.current = f.1,
            None => state.steer_id = None,
        }
    }
    if state.steer_id.is_none() {
        if let Some(f) = fingers.iter().find(|f| f.2 && STEER.has(f.1, size)) {
            state.steer_id = Some(f.0);
            state.origin = f.1;
            state.current = f.1;
        }
    }

    state.gas = held(GAS);
    state.brake = held(BRAKE);
    let handbrake = held(HANDBRAKE);
    let now = time.elapsed_secs();
    if state.gas {
        state.last_gas = now;
    }
    if handbrake && !state.handbrake {
        // Thumb slid (or jumped) from gas to handbrake: keep the revs up.
        state.latched = state.gas || now - state.last_gas < LATCH;
    }
    if !handbrake {
        state.latched = false;
    }
    state.handbrake = handbrake;

    if !tuning.params.auto_gearbox {
        if tapped(SHIFT_UP) {
            car.input.shift = 1;
        }
        if tapped(SHIFT_DOWN) {
            car.input.shift = -1;
        }
    }

    if fingers.is_empty() {
        return;
    }
    let input = &mut car.input;
    input.throttle = if state.gas || (handbrake && state.latched) { 1.0 } else { 0.0 };
    input.brake = if state.brake { 1.0 } else { 0.0 };
    input.handbrake = if handbrake { 1.0 } else { 0.0 };
    if state.steer_id.is_some() {
        let drag = (state.current.x - state.origin.x) / (STEER_RANGE * size.x);
        // Small dead zone in the middle, then linear to full lock.
        let s = ((drag.abs() - 0.06).max(0.0) / 0.94).min(1.0) * drag.signum();
        input.steer = -s;
    }
}

/// Pressed menu buttons queue their action.
pub fn menu_buttons(q: Query<(&Interaction, &MenuButton), Changed<Interaction>>, menu: Res<Menu>, mut actions: ResMut<Actions>) {
    if !menu.open {
        return;
    }
    for (interaction, button) in &q {
        if *interaction == Interaction::Pressed {
            actions.0.push(button.0);
            // Most choices close the menu; toggles keep it open.
            if matches!(button.0, Action::Repair | Action::Reset | Action::Help) {
                actions.0.push(Action::Menu);
            }
        }
    }
}

#[allow(clippy::too_many_arguments)]
pub fn update_touch_ui(
    mode: Res<TouchMode>,
    state: Res<TouchState>,
    tuning: Res<Tuning>,
    menu: Res<Menu>,
    quality: Res<Quality>,
    demo: Res<Demo>,
    paint: Res<Paint>,
    ui_scale: Res<UiScale>,
    audio: Option<Res<CarAudio>>,
    cams: Query<&ChaseCam>,
    mut pads: Query<(&Pad, &mut BackgroundColor, &mut Visibility), (Without<SteerBase>, Without<SteerKnob>, Without<SteerHint>, Without<MenuRoot>)>,
    (mut base, mut knob, mut hint): (
        Query<(&mut Node, &mut Visibility), (With<SteerBase>, Without<Pad>, Without<SteerKnob>, Without<SteerHint>, Without<MenuRoot>)>,
        Query<(&mut Node, &mut Visibility), (With<SteerKnob>, Without<Pad>, Without<SteerBase>, Without<SteerHint>, Without<MenuRoot>)>,
        Query<&mut Visibility, (With<SteerHint>, Without<Pad>, Without<SteerBase>, Without<SteerKnob>, Without<MenuRoot>)>,
    ),
    mut root: Query<&mut Visibility, (With<MenuRoot>, Without<Pad>, Without<SteerBase>, Without<SteerKnob>, Without<SteerHint>)>,
    mut labels: Query<(&MenuLabel, &mut Text)>,
    mut buttons: Query<(&Interaction, &mut BackgroundColor), (With<MenuButton>, Without<Pad>)>,
) {
    let show = |b: bool| if b { Visibility::Inherited } else { Visibility::Hidden };
    for mut vis in &mut root {
        *vis = if menu.open { Visibility::Visible } else { Visibility::Hidden };
    }
    if menu.open {
        let on_off = |b: bool| if b { "On" } else { "Off" };
        let cam = cams.single().map(|c| c.mode.label()).unwrap_or("Chase");
        let muted = audio.as_deref().is_some_and(is_muted);
        for (label, mut text) in &mut labels {
            let p = &tuning.params;
            let value = match label.0 {
                Action::Menu => "Resume".to_string(),
                Action::Camera => format!("Camera: {cam}"),
                Action::Paint => format!("Paint: {}", PAINTS[paint.index].0),
                Action::Repair => "Repair car".into(),
                Action::Reset => "Back to track".into(),
                Action::Autopilot => format!("Autopilot: {}", on_off(demo.on)),
                Action::Gearbox => format!("Gearbox: {}", if p.auto_gearbox { "Auto" } else { "Manual" }),
                Action::Assist => format!("Drift assist: {}", assist_label(p.drift_assist)),
                Action::Abs => format!("ABS: {}", on_off(p.abs)),
                Action::Tcs => format!("Traction ctrl: {}", on_off(p.tcs)),
                Action::Quality => format!("Graphics: {}", quality.label()),
                Action::Mute => format!("Sound: {}", on_off(!muted)),
                Action::Help => "How to play".into(),
                Action::Quit => "Quit".into(),
            };
            if text.0 != value {
                text.0 = value;
            }
        }
        for (interaction, mut bg) in &mut buttons {
            bg.0 = match interaction {
                Interaction::Pressed => Color::srgba(1.0, 0.55, 0.12, 0.6),
                Interaction::Hovered => Color::srgba(1.0, 1.0, 1.0, 0.18),
                Interaction::None => Color::srgba(1.0, 1.0, 1.0, 0.1),
            };
        }
    }
    if !mode.enabled {
        return;
    }

    let manual = !tuning.params.auto_gearbox;
    for (pad, mut bg, mut vis) in &mut pads {
        let pressed = match pad {
            Pad::Gas => state.gas,
            Pad::Brake => state.brake,
            Pad::Handbrake => state.handbrake,
            _ => false,
        };
        bg.0 = Color::srgba(1.0, 1.0, 1.0, if pressed { 0.42 } else { 0.14 });
        let visible = match pad {
            Pad::Pause => true,
            Pad::ShiftUp | Pad::ShiftDown => manual && !menu.open,
            _ => !menu.open,
        };
        *vis = show(visible);
    }

    // Steering ring at the touch-down point, knob under the thumb (clamped to full lock).
    let steering = state.steer_id.is_some() && !menu.open;
    let k = ui_scale.0.max(0.01);
    if let Ok((mut node, mut vis)) = base.single_mut() {
        *vis = show(steering);
        node.left = Val::Px((state.origin.x - 70.0 * k) / k);
        node.top = Val::Px((state.origin.y - 70.0 * k) / k);
    }
    if let Ok((mut node, mut vis)) = knob.single_mut() {
        *vis = show(steering);
        let reach = 70.0 * k;
        let x = state.current.x.clamp(state.origin.x - reach, state.origin.x + reach);
        node.left = Val::Px((x - 32.0 * k) / k);
        node.top = Val::Px((state.origin.y - 32.0 * k) / k);
    }
    for mut vis in &mut hint {
        *vis = show(!steering && !menu.open);
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn controls_do_not_overlap() {
        let zones = [GAS, BRAKE, HANDBRAKE, SHIFT_UP, SHIFT_DOWN, PAUSE];
        for (i, a) in zones.iter().enumerate() {
            for b in zones.iter().skip(i + 1) {
                let overlap = a.0 < b.2 && b.0 < a.2 && a.1 < b.3 && b.1 < a.3;
                assert!(!overlap, "zones {:?} and {:?} overlap", (a.0, a.1), (b.0, b.1));
            }
            assert!(a.0 >= STEER.2, "a pedal sits in the steering half");
        }
    }

    #[test]
    fn zones_hit_test_in_window_space() {
        let size = Vec2::new(800.0, 400.0);
        assert!(GAS.has(Vec2::new(740.0, 300.0), size));
        assert!(!GAS.has(Vec2::new(100.0, 300.0), size));
        assert!(STEER.has(Vec2::new(100.0, 300.0), size));
        assert!(PAUSE.has(Vec2::new(780.0, 20.0), size));
    }
}
