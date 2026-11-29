//! On-screen readouts: total and lap scores, the live drift chain, speed,
//! gear and rev bar, pop-up callouts, the tuning panel and the help card.

use bevy::prelude::*;

use crate::physics::REDLINE_RPM;
use crate::damage::Damage;
use crate::touch::TouchMode;
use bevy::window::PrimaryWindow;
use crate::{Help, PlayerCar, Session, Tuning, TUNABLES};

#[derive(Clone, Copy, PartialEq, Eq)]
pub enum Field {
    Total,
    Lap,
    BestLap,
    Chain,
    Mult,
    Angle,
    Popup,
    Speed,
    Gear,
    Toast,
    Tuning,
    Aids,
    Damage,
}

#[derive(Component)]
pub struct HudText(pub Field);

#[derive(Clone, Copy, PartialEq, Eq)]
pub enum Bar {
    Rpm,
    Grace,
}

#[derive(Component)]
pub struct HudBar(pub Bar);

#[derive(Component)]
pub struct TuningPanel;

#[derive(Component)]
pub struct HelpPanel;

/// Big centre callout ("CLIP!", "BANKED", ...).
#[derive(Resource, Default)]
pub struct Popup {
    pub text: String,
    pub color: Color,
    pub life: f32,
}

impl Popup {
    pub fn show(&mut self, text: impl Into<String>, color: Color) {
        self.text = text.into();
        self.color = color;
        self.life = 1.6;
    }
}

/// Small status line (camera, paint, autopilot).
#[derive(Resource, Default)]
pub struct Toast {
    pub text: String,
    pub life: f32,
}

impl Toast {
    pub fn show(&mut self, text: impl Into<String>) {
        self.text = text.into();
        self.life = 2.2;
    }
}

/// Makes the chain number jump when the multiplier climbs.
#[derive(Resource, Default)]
pub struct Punch(pub f32);

pub const ORANGE: Color = Color::srgb(1.0, 0.55, 0.12);
pub const CYAN: Color = Color::srgb(0.4, 0.85, 1.0);
pub const RED: Color = Color::srgb(1.0, 0.28, 0.22);
pub const GREEN: Color = Color::srgb(0.45, 1.0, 0.5);

fn text(value: &str, size: f32, color: Color, field: Option<Field>) -> impl Bundle {
    (
        Text::new(value),
        TextFont { font_size: size, ..default() },
        TextColor(color),
        TextShadow { offset: Vec2::splat(2.0), color: Color::srgba(0.0, 0.0, 0.0, 0.65) },
        HudText(field.unwrap_or(Field::Toast)),
    )
}

pub fn spawn_hud(mut commands: Commands, touch: Res<TouchMode>) {
    let dim = Color::srgba(1.0, 1.0, 1.0, 0.7);

    // Top left: scores.
    commands
        .spawn(Node {
            position_type: PositionType::Absolute,
            left: Val::Px(24.0),
            top: Val::Px(18.0),
            flex_direction: FlexDirection::Column,
            row_gap: Val::Px(2.0),
            ..default()
        })
        .with_children(|p| {
            p.spawn((Text::new("TOTAL"), TextFont { font_size: 13.0, ..default() }, TextColor(dim)));
            p.spawn(text("0", 36.0, Color::WHITE, Some(Field::Total)));
            p.spawn(text("", 17.0, Color::WHITE, Some(Field::Lap)));
            p.spawn(text("", 15.0, CYAN, Some(Field::BestLap)));
            p.spawn(text("", 15.0, RED, Some(Field::Damage)));
        });

    // Top centre: the live chain.
    commands
        .spawn(Node {
            position_type: PositionType::Absolute,
            top: Val::Px(14.0),
            width: Val::Percent(100.0),
            flex_direction: FlexDirection::Column,
            align_items: AlignItems::Center,
            ..default()
        })
        .with_children(|p| {
            p.spawn(Node { flex_direction: FlexDirection::Row, align_items: AlignItems::Baseline, column_gap: Val::Px(14.0), ..default() })
                .with_children(|row| {
                    row.spawn(text("", 52.0, Color::WHITE, Some(Field::Chain)));
                    row.spawn(text("", 30.0, ORANGE, Some(Field::Mult)));
                });
            p.spawn((
                Node { width: Val::Px(260.0), height: Val::Px(5.0), ..default() },
                BackgroundColor(Color::srgba(1.0, 1.0, 1.0, 0.12)),
            ))
            .with_children(|bar| {
                bar.spawn((Node { width: Val::Percent(0.0), height: Val::Percent(100.0), ..default() }, BackgroundColor(ORANGE), HudBar(Bar::Grace)));
            });
            p.spawn(text("", 16.0, dim, Some(Field::Angle)));
        });

    // Centre: pop-up callouts.
    commands
        .spawn(Node {
            position_type: PositionType::Absolute,
            top: Val::Percent(30.0),
            width: Val::Percent(100.0),
            justify_content: JustifyContent::Center,
            ..default()
        })
        .with_children(|p| {
            p.spawn(text("", 34.0, Color::WHITE, Some(Field::Popup)));
        });

    // Speedo, gear, rev bar: bottom right, or bottom centre between the
    // steering area and the pedals on a phone.
    let speedo = if touch.enabled {
        Node {
            position_type: PositionType::Absolute,
            left: Val::Vw(50.0),
            width: Val::Vw(23.0),
            bottom: Val::Vh(3.0),
            flex_direction: FlexDirection::Column,
            align_items: AlignItems::Center,
            row_gap: Val::Px(4.0),
            ..default()
        }
    } else {
        Node {
            position_type: PositionType::Absolute,
            right: Val::Px(28.0),
            bottom: Val::Px(22.0),
            flex_direction: FlexDirection::Column,
            align_items: AlignItems::FlexEnd,
            row_gap: Val::Px(4.0),
            ..default()
        }
    };
    commands
        .spawn(speedo)
        .with_children(|p| {
            p.spawn(Node { flex_direction: FlexDirection::Row, align_items: AlignItems::Baseline, column_gap: Val::Px(10.0), ..default() })
                .with_children(|row| {
                    row.spawn(text("", 13.0, Color::srgba(1.0, 1.0, 1.0, 0.6), Some(Field::Aids)));
                    row.spawn(text("1", 30.0, ORANGE, Some(Field::Gear)));
                    row.spawn(text("0", 64.0, Color::WHITE, Some(Field::Speed)));
                    row.spawn((Text::new("km/h"), TextFont { font_size: 15.0, ..default() }, TextColor(dim)));
                });
            p.spawn((Node { width: Val::Px(240.0), height: Val::Px(8.0), ..default() }, BackgroundColor(Color::srgba(1.0, 1.0, 1.0, 0.12))))
                .with_children(|bar| {
                    bar.spawn((Node { width: Val::Percent(0.0), height: Val::Percent(100.0), ..default() }, BackgroundColor(Color::WHITE), HudBar(Bar::Rpm)));
                });
        });

    // Bottom left: key hints and status toasts.
    commands
        .spawn(Node {
            position_type: PositionType::Absolute,
            left: Val::Px(24.0),
            bottom: Val::Px(20.0),
            flex_direction: FlexDirection::Column,
            row_gap: Val::Px(4.0),
            ..default()
        })
        .with_children(|p| {
            p.spawn(text("", 17.0, GREEN, Some(Field::Toast)));
            if !touch.enabled {
                p.spawn((
                    Text::new("H help   Tab menu   F1 tune   C camera   P paint   R reset   F repair   T autopilot"),
                    TextFont { font_size: 13.0, ..default() },
                    TextColor(Color::srgba(1.0, 1.0, 1.0, 0.55)),
                ));
            }
        });

    // Right: tuning panel.
    commands
        .spawn((
            Node {
                position_type: PositionType::Absolute,
                right: Val::Px(24.0),
                top: Val::Px(90.0),
                padding: UiRect::all(Val::Px(14.0)),
                ..default()
            },
            BackgroundColor(Color::srgba(0.05, 0.06, 0.08, 0.78)),
            Visibility::Hidden,
            TuningPanel,
        ))
        .with_children(|p| {
            p.spawn(text("", 15.0, Color::WHITE, Some(Field::Tuning)));
        });

    // Centre: help card (shown at start, toggled with H).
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
            Visibility::Visible,
            HelpPanel,
        ))
        .with_children(|p| {
            p.spawn((
                Node { padding: UiRect::axes(Val::Px(28.0), Val::Px(20.0)), flex_direction: FlexDirection::Column, row_gap: Val::Px(6.0), ..default() },
                BackgroundColor(Color::srgba(0.04, 0.05, 0.07, 0.82)),
            ))
            .with_children(|card| {
                card.spawn((Text::new("COUNTERSTEER"), TextFont { font_size: 34.0, ..default() }, TextColor(ORANGE)));
                let help = if touch.enabled { HELP_TOUCH } else { HELP };
                card.spawn((Text::new(help), TextFont { font_size: 16.0, ..default() }, TextColor(Color::WHITE)));
            });
        });
}

const HELP_TOUCH: &str = "\
Left half of the screen: put a thumb down and drag to steer.
Right side: GAS, BRAKE and HAND BRAKE. Hold BRAKE at a stop to reverse.
II pauses: camera, paint, repair, gearbox, assists, graphics, sound.

Slide to score: more angle and more speed score faster.
Keep sliding to build the multiplier, link slides within the
orange bar, and sweep past the glowing posts for a CLIP bonus.
Walls and spins lose the chain. Beat your best lap to set a ghost.

Drift tip: slide your thumb from GAS onto HAND BRAKE (the revs stay
up), let go, then countersteer and hold GAS to keep the angle.

Tap anywhere to start.";

const HELP: &str = "\
W / Up         throttle            Gamepad: RT throttle, LT brake
S / Down       brake, reverse               left stick steer
A D / arrows   steer                        A / RB handbrake
Space          handbrake

Slide to score: more angle and more speed score faster.
Keep sliding to build the multiplier, link slides within the
orange bar, and sweep past the glowing posts for a CLIP bonus.
Walls and spins lose the chain. Beat your best lap to set a ghost.

E / Q shift up / down (manual)   G auto / manual gearbox
B ABS   X traction control   F1 tuning (1-8 pick, - / = change)
C camera   P paint   R reset   F repair   T autopilot   M mute   H help   Esc quit

Drift tip: keep the throttle pinned while you pull the handbrake,
then countersteer and feed the throttle to hold the angle.";

pub fn update_hud(
    time: Res<Time>,
    car: Res<PlayerCar>,
    session: Res<Session>,
    tuning: Res<Tuning>,
    help: Res<Help>,
    damage: Res<Damage>,
    touch: Res<TouchMode>,
    mut popup: ResMut<Popup>,
    mut toast: ResMut<Toast>,
    mut punch: ResMut<Punch>,
    mut texts: Query<(&HudText, &mut Text, &mut TextColor, &mut TextFont)>,
    mut bars: Query<(&HudBar, &mut Node, &mut BackgroundColor)>,
    mut panels: Query<(&mut Visibility, Has<TuningPanel>), Or<(With<TuningPanel>, With<HelpPanel>)>>,
) {
    let dt = time.delta_secs();
    popup.life = (popup.life - dt).max(0.0);
    toast.life = (toast.life - dt).max(0.0);
    punch.0 = (punch.0 - dt * 4.0).max(0.0);
    let s = &car.state;
    let sc = &session.scorer;
    let slip = s.slip_angle_deg().abs();

    for (field, mut t, mut color, mut font) in &mut texts {
        let value = match field.0 {
            Field::Total => group(sc.total),
            Field::Lap => {
                if session.racing {
                    format!("LAP {}   {}   {} pts", session.lap, clock(session.lap_time), group(sc.lap_points))
                } else {
                    "Cross the line to start a lap".into()
                }
            }
            Field::BestLap => match (session.best_lap_points, session.last_lap_points) {
                (Some(best), Some(last)) => format!("BEST LAP {}   LAST {}", group(best), group(last)),
                (Some(best), None) => format!("BEST LAP {}", group(best)),
                _ => String::new(),
            },
            Field::Chain => {
                font.font_size = 52.0 * (1.0 + 0.22 * punch.0);
                if sc.chain_active() { group(sc.chain) } else { String::new() }
            }
            Field::Mult => {
                if sc.chain_active() { format!("x{:.1}", sc.multiplier) } else { String::new() }
            }
            Field::Angle => {
                if sc.drifting { format!("{slip:.0}°") } else { String::new() }
            }
            Field::Popup => {
                let a = (popup.life / 0.4).min(1.0);
                color.0 = popup.color.with_alpha(a);
                font.font_size = 34.0 + 10.0 * ((popup.life - 1.3).max(0.0) / 0.3);
                // The drop shadow doesn't fade with the text, so clear it when done.
                if popup.life > 0.0 { popup.text.clone() } else { String::new() }
            }
            Field::Speed => format!("{:.0}", s.speed() * 3.6),
            Field::Gear => match s.gear {
                -1 => "R".into(),
                0 => "N".into(),
                g => format!("{g}"),
            },
            Field::Toast => {
                color.0 = GREEN.with_alpha((toast.life / 0.5).min(1.0));
                if toast.life > 0.0 { toast.text.clone() } else { String::new() }
            }
            Field::Tuning => tuning_text(&tuning),
            Field::Damage => {
                let d = damage.total();
                if d > 0.005 {
                    color.0 = if d > 0.5 { RED } else { ORANGE };
                    let how = if touch.enabled { "repair in the menu" } else { "F to repair" };
                    format!("DAMAGE {:.0}%   {how}", d * 100.0)
                } else {
                    String::new()
                }
            }
            Field::Aids => {
                let p = &tuning.params;
                let mut aids = vec![if p.auto_gearbox { "AUTO" } else { "MANUAL" }];
                if p.abs {
                    aids.push("ABS");
                }
                if p.tcs {
                    aids.push("TCS");
                }
                aids.join("  ")
            }
        };
        if t.0 != value {
            t.0 = value;
        }
    }

    for (bar, mut node, mut bg) in &mut bars {
        match bar.0 {
            Bar::Rpm => {
                let f = (s.rpm / REDLINE_RPM).clamp(0.0, 1.0);
                node.width = Val::Percent(f * 100.0);
                bg.0 = if f > 0.92 { RED } else { Color::WHITE };
            }
            Bar::Grace => {
                let f = if sc.chain_active() { sc.grace_fraction() } else { 0.0 };
                node.width = Val::Percent(f * 100.0);
            }
        }
    }

    for (mut vis, is_tuning) in &mut panels {
        let show = if is_tuning { tuning.open } else { help.open };
        *vis = if show { Visibility::Visible } else { Visibility::Hidden };
    }
}

/// Shrink the HUD on small screens (designed for 1280x720 logical pixels).
pub fn fit_ui_scale(windows: Query<&Window, With<PrimaryWindow>>, mut scale: ResMut<UiScale>) {
    let Ok(w) = windows.single() else { return };
    let fit = (w.width() / 1280.0).min(w.height() / 720.0).clamp(0.55, 1.0);
    if (scale.0 - fit).abs() > 0.01 {
        scale.0 = fit;
    }
}

fn tuning_text(tuning: &Tuning) -> String {
    let mut out = String::from("TUNING   (1-8 pick, - / = change, 0 reset)\n\n");
    for (i, t) in TUNABLES.iter().enumerate() {
        let mark = if i == tuning.selected { ">" } else { " " };
        out.push_str(&format!("{mark} {}  {:<16} {}\n", i + 1, t.name, (t.show)(&tuning.params)));
    }
    out
}

/// 12345.6 -> "12,346".
pub fn group(v: f64) -> String {
    let n = v.round().max(0.0) as u64;
    let s = n.to_string();
    let mut out = String::new();
    for (i, c) in s.chars().enumerate() {
        if i > 0 && (s.len() - i) % 3 == 0 {
            out.push(',');
        }
        out.push(c);
    }
    out
}

/// Seconds -> "1:23.4".
pub fn clock(t: f32) -> String {
    let m = (t / 60.0).floor();
    format!("{}:{:04.1}", m, t - m * 60.0)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn formats_numbers_and_times() {
        assert_eq!(group(0.0), "0");
        assert_eq!(group(999.4), "999");
        assert_eq!(group(1234567.0), "1,234,567");
        assert_eq!(clock(83.44), "1:23.4");
        assert_eq!(clock(5.0), "0:05.0");
    }
}
