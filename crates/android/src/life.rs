//! Daily life: greetings, the daily gift, trips, focus mode, the schedule, the gallery and
//! noticing that the owner is away.

use std::time::Instant;

use serde_json::{Value, json};
use vpet_content::PhotoDef;
use vpet_core::{
    WorkKind, WorkSession,
    behaviour::{greeting, is_night},
    life::{self, DESTINATIONS, FocusEvent},
    schedule::Entry,
};

use crate::{MobileEngine, anim::ActionState, unix_now};

const BREAK_MINS: u32 = 10;
/// The most a quick button spends.
const QUICK_PRICE_CAP: f64 = 30.0;
/// Screen-off time after which the owner counts as having been away.
const AWAY_SECS: u64 = 5 * 60;

#[derive(Debug, Default)]
pub struct LifeState {
    greeted: bool,
    was_night: bool,
    photo_check_in: f64,
    screen_off_at: Option<Instant>,
    welcome: bool,
}

/// Seconds east of UTC at `now`.
fn utc_offset(now: i64) -> i64 {
    // SAFETY: `localtime_r` only writes into the `tm` we own.
    unsafe {
        let time = now as libc::time_t;
        let mut tm: libc::tm = std::mem::zeroed();
        if libc::localtime_r(&time, &mut tm).is_null() {
            0
        } else {
            // `c_long` is 32-bit on some targets.
            #[allow(clippy::useless_conversion)]
            let offset = i64::from(tm.tm_gmtoff);
            offset
        }
    }
}

/// Unix seconds shifted to the local calendar.
fn local_now() -> i64 {
    let now = unix_now();
    now + utc_offset(now)
}

const fn local_hour(local: i64) -> u32 {
    (local.rem_euclid(86_400) / 3600) as u32
}

impl MobileEngine {
    /// Run on every tick.
    pub(crate) fn life_tick(&mut self, dt_secs: f64) {
        let now = unix_now();
        let local = local_now();
        let hour = local_hour(local);
        let prefs = self.world.prefs;
        let night = prefs.follow_clock && is_night(hour);
        let focusing = self.world.focus.is_some_and(|f| !f.resting);
        let busy = focusing || self.world.trip.is_some();
        self.anim
            .set_rhythm(prefs.liveliness, prefs.naps, night, busy);
        let idle = matches!(self.anim.state(), ActionState::Idle) && !self.world.pet.sleeping;

        if self.life.welcome {
            self.life.welcome = false;
            self.say("Welcome back! I missed you.", 5_000);
        } else if prefs.follow_clock {
            if idle && !self.life.greeted {
                self.life.greeted = true;
                self.say(greeting(hour), 4_000);
            } else if self.life.was_night && !night && idle {
                self.say(greeting(hour), 4_000);
            }
        }
        if !night || idle {
            self.life.was_night = night;
        }

        if self.anim.take_talk() && idle && self.anim.bubble_text().is_none() {
            self.small_talk();
        }

        if prefs.daily_gift && idle && self.anim.bubble_text().is_none() {
            let catalog = self.gift_catalog(now);
            if let Some(gifts) = self
                .world
                .claim_daily_gift(local.div_euclid(86_400), &catalog)
            {
                self.say(&format!("Daily gift: {}!", gifts.join(", ")), 8_000);
            }
        }

        if self.world.trip.is_some() {
            let catalog = self.gift_catalog(now);
            if let Some(report) = self.world.finish_trip(now, &catalog) {
                let got = report.souvenirs.join(", ");
                self.say(
                    &format!("I'm back from the {}! I brought {got}.", report.place),
                    9_000,
                );
                self.redraw_pet();
            }
        }

        self.focus_tick(now);

        if let Some(name) = self.world.schedule_next(dt_secs) {
            self.start_from_schedule(&name, now);
        }

        self.life.photo_check_in -= dt_secs;
        if self.life.photo_check_in <= 0.0 {
            self.life.photo_check_in = 30.0;
            self.unlock_photos(local);
        }
    }

    /// The overlay stops ticking while the screen is off; a long pause means the owner left.
    pub fn set_screen(&mut self, on: bool) {
        if !on {
            self.life.screen_off_at = Some(Instant::now());
        } else if let Some(off) = self.life.screen_off_at.take()
            && self.world.prefs.notice_away
            && off.elapsed().as_secs() >= AWAY_SECS
        {
            self.life.welcome = true;
        }
    }

    fn say(&mut self, text: &str, ms: u32) {
        self.anim.show_bubble(text, ms);
    }

    fn redraw_pet(&mut self) {
        self.last_clip_key.clear();
    }

    /// Say where the pet is instead of acting while it travels.
    pub(crate) fn busy_travelling(&mut self) -> bool {
        let Some(trip) = &self.world.trip else {
            return false;
        };
        let text = format!(
            "Postcard from the {}: back in {} min!",
            trip.place,
            trip.mins_left(unix_now())
        );
        self.say(&text, 4_000);
        true
    }

    fn small_talk(&mut self) {
        let seed = self.world.rng.next_u64();
        let line = self.content.texts.pick_click_text(
            self.world.pet.mode,
            self.world.pet.likability,
            "Nomal",
            seed,
        );
        let Some(text) = line.map(|l| l.text.clone()) else {
            return;
        };
        self.world.statistics.count("stat_say_times", 1.0);
        self.say(&text, 5_000);
        self.anim.request_state(
            ActionState::Saying,
            false,
            &self.anim_index,
            &mut self.world,
        );
    }

    fn gift_catalog(&self, now: i64) -> Vec<String> {
        self.content
            .foods
            .on_sale(now)
            .into_iter()
            .map(|f| f.name.clone())
            .collect()
    }

    fn focus_tick(&mut self, now: i64) {
        match self.world.focus_step(now) {
            Some(FocusEvent::Break) => {
                let mins = life::BREAK_MINS;
                self.say(&format!("Great focus! Take a {mins} minute break."), 9_000);
                self.stop_studying();
            }
            Some(FocusEvent::Focus) => self.say("Break is over, let's focus again!", 6_000),
            Some(FocusEvent::Done) => {
                self.say("All rounds done. You did great today!", 9_000);
                self.stop_studying();
            }
            None => {}
        }
        let focusing = self.world.focus.is_some_and(|f| !f.resting);
        if focusing
            && self.world.active_work.is_none()
            && matches!(
                self.anim.state(),
                ActionState::Idle | ActionState::Nap { .. }
            )
        {
            let graph = self
                .pet_cfg
                .works
                .iter()
                .find(|w| w.kind == vpet_content::WorkKind::Study)
                .map(|w| w.graph.clone());
            if let Some(graph) = graph {
                self.anim.request_state(
                    ActionState::Working { graph },
                    true,
                    &self.anim_index,
                    &mut self.world,
                );
            }
        }
    }

    /// Leave the study animation that focus mode started.
    fn stop_studying(&mut self) {
        if self.world.active_work.is_none()
            && matches!(self.anim.state(), ActionState::Working { .. })
        {
            self.anim
                .request_state(ActionState::Idle, true, &self.anim_index, &mut self.world);
        }
    }

    fn start_from_schedule(&mut self, name: &str, now: i64) {
        let Some(def) = self.pet_cfg.works.iter().find(|w| w.name == name).cloned() else {
            self.world.planner.stop();
            self.say(&format!("I don't know how to do {name}."), 4_000);
            return;
        };
        let graph = def.graph.clone();
        let session = WorkSession::new(def.spec.clone());
        match self.world.start_scheduled(session, def.level_limit, now) {
            Ok(()) => {
                self.anim.request_state(
                    ActionState::Working { graph },
                    true,
                    &self.anim_index,
                    &mut self.world,
                );
                self.say(&format!("Next on the schedule: {name}"), 4_000);
            }
            Err(err) => self.say(&format!("Schedule stopped: {err}."), 6_000),
        }
    }

    fn unlock_photos(&mut self, local: i64) {
        let new: Vec<(String, String)> = self
            .content
            .photos
            .iter()
            .filter(|p| !self.world.photos.contains(&p.id) && p.earned(&self.world, local))
            .map(|p| (p.id.clone(), p.name.clone()))
            .collect();
        let message = match new.as_slice() {
            [] => return,
            [(_, name)] => format!("New photo in the gallery: {name}"),
            many => format!("{} new photos in the gallery!", many.len()),
        };
        self.world.photos.extend(new.into_iter().map(|(id, _)| id));
        self.say(&message, 6_000);
    }

    fn photo_json(&self, photo: &PhotoDef, local: i64) -> Value {
        let price = photo.for_sale(&self.world, local);
        json!({
            "id": photo.id,
            "name": photo.name,
            "desc": photo.desc,
            "owned": self.world.photos.contains(&photo.id),
            "price": price,
            "requirement": photo.requirement(),
            "archive": photo.archive.to_string_lossy(),
            "entry": photo.entry,
        })
    }

    /// Gallery list: unlocked first, then buyable, then the rest.
    #[must_use]
    pub fn gallery_json(&self) -> String {
        let local = local_now();
        let mut photos: Vec<&PhotoDef> = self.content.photos.iter().collect();
        photos.sort_by_key(|p| {
            if self.world.photos.contains(&p.id) {
                0
            } else if p.for_sale(&self.world, local).is_some() {
                1
            } else {
                2
            }
        });
        Value::Array(
            photos
                .into_iter()
                .map(|p| self.photo_json(p, local))
                .collect(),
        )
        .to_string()
    }

    /// Everything the daily-life screen shows.
    #[must_use]
    pub fn life_json(&self) -> String {
        let now = unix_now();
        let world = &self.world;
        let level = world.pet.level;
        let packages: Vec<Value> = self
            .content
            .packages
            .iter()
            .map(|o| {
                json!({
                    "name": o.name,
                    "kind": o.kind.as_str(),
                    "price": o.price_for(level),
                    "days": o.days,
                    "commission": o.commission,
                })
            })
            .collect();
        let signed: Vec<String> = [WorkKind::Work, WorkKind::Study]
            .into_iter()
            .filter_map(|kind| {
                let p = world.planner.package(kind).filter(|p| p.is_active(now))?;
                let days = (p.ends_at_unix - now + 86_399) / 86_400;
                Some(format!(
                    "{}: {} · {days} d · jobs up to Lv.{}",
                    kind.as_str(),
                    p.offer.name,
                    p.offer.covers(p.signed_level)
                ))
            })
            .collect();
        json!({
            "money": world.pet.money,
            "trip": world.trip.as_ref().map(|t| json!({
                "place": t.place,
                "mins_left": t.mins_left(now),
            })),
            "destinations": DESTINATIONS.iter().map(|d| json!({
                "name": d.name,
                "cost": d.cost,
                "mins": d.mins,
                "souvenirs": d.souvenirs,
            })).collect::<Vec<_>>(),
            "focus": world.focus.map(|f| json!({
                "resting": f.resting,
                "mins_left": f.mins_left(now),
            })),
            "plan": world.planner.entries.iter().map(Entry::label).collect::<Vec<_>>(),
            "running": world.planner.running,
            "signed": signed,
            "packages": packages,
            "prefs": {
                "liveliness": world.prefs.liveliness.label(),
                "naps": world.prefs.naps,
                "clock": world.prefs.follow_clock,
                "away": world.prefs.notice_away,
                "gift": world.prefs.daily_gift,
            },
            "photos_owned": world.photos.len(),
            "photos_total": self.content.photos.len(),
        })
        .to_string()
    }

    /// A command from the menu, such as `trip:Park`. Returns an error message, or `ok`.
    pub fn life_action(&mut self, action: &str) -> String {
        let now = unix_now();
        let (verb, arg) = action.split_once(':').unwrap_or((action, ""));
        let result: Result<(), String> = match verb {
            "trip" => life::destination(arg)
                .ok_or_else(|| format!("unknown place {arg}"))
                .and_then(|to| {
                    self.stop_studying();
                    self.world.start_trip(to, now).map_err(|e| e.to_string())?;
                    self.anim.request_state(
                        ActionState::Idle,
                        true,
                        &self.anim_index,
                        &mut self.world,
                    );
                    self.say(&format!("Off to the {}! See you soon.", to.name), 6_000);
                    self.redraw_pet();
                    Ok(())
                }),
            "recall" => {
                if self.world.recall_trip() {
                    self.say("I'm home early.", 4_000);
                    self.redraw_pet();
                }
                Ok(())
            }
            "focus" => {
                if self.world.trip.is_some() {
                    Err("I'm still travelling!".to_owned())
                } else {
                    if self.world.toggle_focus(now) {
                        let mins = life::FOCUS_MINS;
                        self.say(&format!("Let's focus for {mins} minutes."), 5_000);
                    } else {
                        self.stop_studying();
                        self.say("Focus mode off.", 3_000);
                    }
                    Ok(())
                }
            }
            "plan_add" => {
                if self.world.planner.add(Entry::Activity(arg.to_owned())) {
                    Ok(())
                } else {
                    Err("The schedule is full".to_owned())
                }
            }
            "plan_break" => {
                self.world.planner.add(Entry::Break { mins: BREAK_MINS });
                Ok(())
            }
            "plan_run" => {
                if self.world.planner.running {
                    self.world.planner.stop();
                } else {
                    self.world.planner.running = !self.world.planner.entries.is_empty();
                }
                Ok(())
            }
            "plan_clear" => {
                self.world.planner.clear();
                Ok(())
            }
            "package" => arg
                .parse::<usize>()
                .ok()
                .and_then(|i| self.content.packages.get(i).cloned())
                .ok_or_else(|| "unknown package".to_owned())
                .and_then(|offer| {
                    self.world
                        .sign_package(&offer, now)
                        .map_err(|e| e.to_string())?;
                    self.say(&format!("Signed: {}", offer.name), 4_000);
                    Ok(())
                }),
            "pref" => {
                let prefs = &mut self.world.prefs;
                match arg {
                    "liveliness" => prefs.liveliness = prefs.liveliness.next(),
                    "naps" => prefs.naps ^= true,
                    "clock" => prefs.follow_clock ^= true,
                    "away" => prefs.notice_away ^= true,
                    "gift" => prefs.daily_gift ^= true,
                    _ => {}
                }
                Ok(())
            }
            "buy_photo" => self.buy_photo(arg),
            "buy" => self.buy_food(arg),
            "quick_snack" => self.quick_feed("Snack", "Snack"),
            "quick_drink" => self.quick_feed("Drink", "water"),
            "party" => {
                if !self.busy_travelling() {
                    self.anim.on_bday(&self.anim_index, &mut self.world);
                }
                Ok(())
            }
            _ => Err(format!("unknown action {verb}")),
        };
        let _ = self.save_store.save_world(&self.world);
        match result {
            Ok(()) => "ok".to_owned(),
            Err(err) => err,
        }
    }

    /// Feed a random cheap (or already owned) food of `category`, or `fallback` without one.
    fn quick_feed(&mut self, category: &str, fallback: &str) -> Result<(), String> {
        let money = self.world.pet.money.min(QUICK_PRICE_CAP);
        let pool: Vec<&str> = self
            .content
            .foods
            .on_sale(unix_now())
            .into_iter()
            .filter(|f| f.category.eq_ignore_ascii_case(category))
            .filter(|f| f.price <= money || self.world.inventory.count(&f.name) > 0)
            .map(|f| f.name.as_str())
            .collect();
        let name = if pool.is_empty() {
            fallback.to_owned()
        } else {
            pool[self.world.rng.next_index(pool.len())].to_owned()
        };
        match self.feed(&name).strip_prefix("feed_error: ") {
            Some(err) => Err(err.to_owned()),
            None => Ok(()),
        }
    }

    /// Put one of `name` into the backpack.
    fn buy_food(&mut self, name: &str) -> Result<(), String> {
        let now = unix_now();
        let effect = self
            .content
            .foods
            .get(name)
            .filter(|f| f.is_sold(now))
            .map(vpet_content::FoodItem::to_effect)
            .ok_or_else(|| format!("{name} is not on sale"))?;
        let owned = self.world.buy(&effect, 1).map_err(|e| e.to_string())?;
        self.say(&format!("{name} is in the backpack (x{owned})"), 2_500);
        Ok(())
    }

    fn buy_photo(&mut self, id: &str) -> Result<(), String> {
        if self.world.photos.contains(id) {
            return Ok(());
        }
        let price = self
            .content
            .photos
            .iter()
            .find(|p| p.id == id)
            .and_then(|p| p.for_sale(&self.world, local_now()))
            .ok_or_else(|| "Not for sale yet".to_owned())?;
        if self.world.pet.money < f64::from(price) {
            return Err("Not enough money".to_owned());
        }
        self.world.pet.money -= f64::from(price);
        self.world.photos.insert(id.to_owned());
        Ok(())
    }
}
