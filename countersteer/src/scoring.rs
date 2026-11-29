//! Drift scoring. Points flow while the car slides: more angle and more speed
//! score faster. Slides link into a chain; the chain's multiplier climbs the
//! longer it lives. Stop sliding for longer than the grace period and the chain
//! banks; touch a wall or spin and it's gone.

/// Slip below this is just grip driving.
pub const MIN_ANGLE: f32 = 12.0;
/// Past this the car is going backwards: no points.
pub const MAX_ANGLE: f32 = 100.0;
/// Slip beyond this at speed counts as a spin.
pub const SPIN_ANGLE: f32 = 125.0;
pub const MIN_SPEED: f32 = 7.0;
pub const GRACE: f32 = 1.6;
pub const MULT_STEP_TIME: f32 = 2.0;
pub const MAX_MULT: f32 = 5.0;

#[derive(Clone, Debug, PartialEq)]
pub enum ScoreEvent {
    Banked(f64),
    Lost(f64),
    Multiplier(f32),
    Clip(f64),
}

#[derive(Clone, Debug, Default)]
pub struct DriftScorer {
    pub total: f64,
    /// Points earned this lap (banked chains only).
    pub lap_points: f64,
    /// Points in the live chain, not yet banked.
    pub chain: f64,
    pub multiplier: f32,
    pub drifting: bool,
    /// Seconds of actual sliding in the current chain.
    chain_time: f32,
    grace_left: f32,
    pub best_chain: f64,
}

impl DriftScorer {
    pub fn new() -> Self {
        Self { multiplier: 1.0, ..Default::default() }
    }

    pub fn chain_active(&self) -> bool {
        self.chain > 0.0
    }

    /// Fraction of the grace period left (1 = still sliding).
    pub fn grace_fraction(&self) -> f32 {
        if self.drifting { 1.0 } else { (self.grace_left / GRACE).clamp(0.0, 1.0) }
    }

    pub fn update(&mut self, dt: f32, speed: f32, slip_deg: f32, events: &mut Vec<ScoreEvent>) {
        let angle = slip_deg.abs();
        if speed > MIN_SPEED && angle > SPIN_ANGLE {
            self.lose(events);
            return;
        }
        self.drifting = speed > MIN_SPEED && angle > MIN_ANGLE && angle < MAX_ANGLE;
        if self.drifting {
            let angle_factor = ((angle - 10.0) / 35.0).clamp(0.0, 1.4);
            self.chain += (speed * angle_factor * 15.0 * self.multiplier * dt) as f64;
            let before = self.chain_time;
            self.chain_time += dt;
            if (before / MULT_STEP_TIME).floor() < (self.chain_time / MULT_STEP_TIME).floor() && self.multiplier < MAX_MULT {
                self.multiplier = (self.multiplier + 0.5).min(MAX_MULT);
                events.push(ScoreEvent::Multiplier(self.multiplier));
            }
            self.grace_left = GRACE;
        } else if self.chain_active() {
            self.grace_left -= dt;
            if self.grace_left <= 0.0 {
                self.bank(events);
            }
        }
    }

    /// The car passed a clip zone while sliding.
    pub fn clip(&mut self, events: &mut Vec<ScoreEvent>) {
        if !self.drifting {
            return;
        }
        let bonus = 500.0 * self.multiplier as f64;
        self.chain += bonus;
        self.multiplier = (self.multiplier + 0.5).min(MAX_MULT);
        events.push(ScoreEvent::Clip(bonus));
    }

    /// A hard enough wall hit throws the chain away.
    pub fn wall_hit(&mut self, events: &mut Vec<ScoreEvent>) {
        self.lose(events);
    }

    /// Bank whatever is live, e.g. at a reset.
    pub fn bank(&mut self, events: &mut Vec<ScoreEvent>) {
        if self.chain > 0.0 {
            let pts = self.chain.round();
            self.total += pts;
            self.lap_points += pts;
            self.best_chain = self.best_chain.max(pts);
            events.push(ScoreEvent::Banked(pts));
        }
        self.reset_chain();
    }

    fn lose(&mut self, events: &mut Vec<ScoreEvent>) {
        if self.chain > 0.0 {
            events.push(ScoreEvent::Lost(self.chain.round()));
        }
        self.reset_chain();
    }

    fn reset_chain(&mut self) {
        self.chain = 0.0;
        self.chain_time = 0.0;
        self.multiplier = 1.0;
        self.drifting = false;
        self.grace_left = 0.0;
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    const DT: f32 = 1.0 / 120.0;

    fn slide(s: &mut DriftScorer, ev: &mut Vec<ScoreEvent>, secs: f32, speed: f32, angle: f32) {
        for _ in 0..(secs / DT) as usize {
            s.update(DT, speed, angle, ev);
        }
    }

    #[test]
    fn grip_driving_scores_nothing() {
        let mut s = DriftScorer::new();
        let mut ev = Vec::new();
        slide(&mut s, &mut ev, 3.0, 30.0, 6.0);
        assert_eq!(s.chain, 0.0);
    }

    #[test]
    fn chain_builds_multiplier_and_banks_after_grace() {
        let mut s = DriftScorer::new();
        let mut ev = Vec::new();
        slide(&mut s, &mut ev, 4.5, 20.0, 40.0);
        assert!(s.multiplier >= 2.0, "multiplier {}", s.multiplier);
        let live = s.chain;
        assert!(live > 1000.0, "chain {live}");
        slide(&mut s, &mut ev, GRACE + 0.1, 20.0, 0.0);
        assert_eq!(s.chain, 0.0);
        assert!((s.total - live.round()).abs() < 1.0);
        assert!(ev.iter().any(|e| matches!(e, ScoreEvent::Banked(_))));
    }

    #[test]
    fn linked_slides_keep_the_chain() {
        let mut s = DriftScorer::new();
        let mut ev = Vec::new();
        slide(&mut s, &mut ev, 2.5, 20.0, 35.0);
        slide(&mut s, &mut ev, GRACE * 0.5, 20.0, 2.0);
        slide(&mut s, &mut ev, 2.0, 20.0, -35.0);
        assert_eq!(s.total, 0.0, "banked mid-chain");
        assert!(s.multiplier >= 2.0);
    }

    #[test]
    fn wall_and_spin_lose_the_chain() {
        let mut s = DriftScorer::new();
        let mut ev = Vec::new();
        slide(&mut s, &mut ev, 2.0, 20.0, 40.0);
        s.wall_hit(&mut ev);
        assert_eq!((s.chain, s.total), (0.0, 0.0));
        slide(&mut s, &mut ev, 2.0, 20.0, 40.0);
        s.update(DT, 15.0, 150.0, &mut ev);
        assert_eq!((s.chain, s.total), (0.0, 0.0));
    }

    #[test]
    fn clip_needs_a_slide() {
        let mut s = DriftScorer::new();
        let mut ev = Vec::new();
        s.clip(&mut ev);
        assert!(ev.is_empty());
        slide(&mut s, &mut ev, 0.5, 20.0, 40.0);
        s.clip(&mut ev);
        assert!(matches!(ev.last(), Some(ScoreEvent::Clip(_))));
    }
}
