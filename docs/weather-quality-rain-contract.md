# Rain overview quality contract

The overview answers two separate questions: what recent evidence says about rain now, and what the model forecasts for the next hour. A forecast does not fill a missing present assessment. When present rain is unavailable but useful future intervals exist, the card leads with that qualified forecast and immediately states that rain now is unverified. A partial dry forecast describes only its covered periods. An entirely missing forecast has no decorative chart.

The public `HomeRainOverview(brief, locationName, modifier, nowMillis, onOpenSummary, showCurrent)` signature remains compatible. No provider, evaluator freshness threshold, model/radar classification or transition policy is relaxed for this repair.

## One answer (21/12/2026)

Since 22/12/2026 the answer lives in one place, `WeatherSnapshot.rain` (`RainCorrection`): what this phone's radar and barometer know about the next two hours. The background cycle and the Home write it through `WeatherSnapshotStore.correctRain`, the only entry point; everybody reads `WeatherSnapshot.hoursAt(now)`. Home, hourly, daily and precipitation pages, widgets, watch, Aria, notifications, daily summary, personal windows and the shared card therefore show the same percentage for the same hour, whether or not a chart is on screen. `WeatherSnapshot.fused` stays what the models say and is read only by whoever judges the models.

- The correction is computed at the instant of the reading, not when somebody looks, so the numbers do not drift between two screens. Each source holds until **its own** expiry, whoever writes after it: forty-five minutes, from the frame for radar (`RADAR_VALID_MILLIS`) and from the verdict for the barometer, one step more than the slowest cycle, so the answer does not come and go between two rounds. Meanwhile radar weighs less and less, counting from when it was read. After that, or without a reading, the models alone are valid for everybody. «Piove adesso» still needs a frame of at most twenty minutes (`RadarSafety.MAX_FRAME_AGE_MILLIS`): afterwards the same rain is «prevista». It holds within three kilometres, the same radius as the snapshot.
- The barometer weighs most in the first hour and fades to nothing at three hours, so an hour changes a few points at a time as it approaches, never by a step. An hour that has ended keeps the numbers it ended with (`RainCorrection.past`), or the rain radar saw falling in it if that was more.
- Rain radar has seen falling in the current hour is kept with the millimetres that fell (`FusedHour.soFar`): the day keeps its icon and its water even when it is dry again, while «now» goes back to dry at once.
- A reading that says almost the same (less than five points, same levels, same sources) keeps the numbers of the previous one and only extends its expiry (`confirmedBy`): `WeatherSnapshotStore.changes`, which redraws the widgets, does not move; `revisions`, which the open Home follows, does.
- Every fused hour has one value. The chart (`nextHoursAt`) is those same hours cut into five-minute steps; only a change seen by radar splits an hour, and the hour then carries the highest percentage.
- While its reading weighs more than the models, radar decides about now: rain seen here is likely rain, and rain it does not see is not likely just because of the models' millimetres. Where radar sees rain the models did not foresee, the hour gets the rain icon.
- When the models give millimetres but no percentage, none is written: mixing them with the barometer would make a number nobody said.
- The day icon counts the models' hours (`FusedHour.beforeSensors`) plus rain seen by radar, so it does not change with the clock. The day's percentage is the highest of the hours, before and after the correction: with still data «Oggi» does not go down as the hours pass.
- A model round older than ninety minutes decides nothing by itself. Where there is a reading of now it weighs as usual, in the title as in the hours; a notification then needs the sensors to see the rain on their own.
- The condition next to the temperature (header, widget, watch) is the provider's current one unless it contradicts the title; then it is the one of the hour (`NextHoursRainPolicy.conditionNow`).

`RainOutlook` turns those hours into the one answer: how it is now, where rain becomes likely (`likely`), where the next dry hour is. Title, sentence, chart, chips, widgets and notifications read it, so they cannot give two levels or two times. What the brief sees here (a wet quarter of an hour, conflicting sources) can only take «dry» away; a quarter at zero, often interpolated, never turns 95% into «possible». Where the barometer fades and the **percentage** says «likely» again nothing begins, because that point would move with the clock: the screen says «possible». Where the millimetres say it (`RainStretch.sure`, from 0.5 mm) the start is real and is said, whatever the barometer thinks of the hour before: a storm at 95% in forty minutes is «Pioggia probabile dalle 15:00», in the chips, in the widget and in the notification. Without any current evidence the hours are enough to say that rain is expected, never that it is dry. The chart summary is dropped when it would only repeat the title; a dry spell longer than the chart is not given an end («Pioggia probabile fino alle 16:00», not «Finestra asciutta 16:00–16:20»). The title speaks about now ("Pioggia non prevista adesso"), the chart about later. The radar's own line («Possibile arrivo circa …») appears only without the chart, whose sentence already gives that time. «Piove adesso» is said only when a source sees the rain; when the models give it, the chip says «Pioggia prevista».

The thresholds live only in `RainLevels` (`core-model`) and are the same for widgets, watch, notifications and Aria:

| Level | When | Words |
| --- | --- | --- |
| dry | below 25%, below 0.2 mm, no rain icon | «Asciutto», «Finestra asciutta» |
| possible | in between | «Pioggia possibile» |
| likely | from 60%, or 0.5 mm in the mean of the models (0.2 mm when the percentage is missing) | «Pioggia probabile», «Ombrello dalle …» |
| unknown | no percentage and no amount | nothing is claimed |

A dry window needs at least one hour and ends where rain becomes possible, not where it becomes likely.

Notifications (`AlertPolicy`):

- The start is decided by models and radar (`RainOutlook.onset`): the barometer alone never silences it, a valid radar reading can (product decision, 22/12/2026). The words follow the screen: if the barometer has lowered that hour to «possible», the notification says «Pioggia possibile · Verso le 15:00», without a percentage. If rain that is likely by its amount alone (`RainStretch.sure`, from 0.5 mm) comes within two hours the notification is about that one, not about the possible drizzle before it (`RainOutlook.arriving`).
- While it is in the tray the start follows the screen silently: level, time, kind (`NotificationLedger.rainOnset`). It rings again only once, when it had been said or lowered to «possible» and heavy rain not yet announced arrives (`RainStretch.strong`: likely and at least `RainLevels.STRONG_MM`, 1 mm in the hour).
- The end is a forecast and is said as one («Dovrebbe smettere verso le …»), once per rain. `NotificationLedger.rainOpenAtMillis` remembers the rain not yet closed, so the possible hours in between do not swallow the news. If the end moves by a quarter of an hour or more the notification still in the tray is corrected silently; if no end is in sight any more it is withdrawn; once dry it no longer speaks in the future, and if it rains again «Dovrebbe aver già smesso» is withdrawn. It is named after the rain that is ending (`rainKind`), not after the next one. Rain that resumes within two hours neither starts nor ends again.
- «Segui la pioggia» reads the same `RainOutlook` and closes only when it is dry, nothing else is arriving and the episode is over, never because a notification has been withdrawn.
- A personal window warns only where the app itself says «likely» (`RoutineWindowAssessment.rainLevel`).
- If the current hour turns dry earlier than expected the end is announced then, unless rain is still observed or nobody looked in the last 75 minutes (`rainSeenAtMillis`; cycles without a position do not count). «Snooze» postpones the end, quiet hours drop it.
- The rain memory belongs to a place. With GPS its key carries the coordinates: a hundred kilometres away the rain of the previous city does not end.

A bar of the two-hour chart is as wide as its data: one hour, split only where radar sees rain arriving or ending. Its times are clock times. The gap legend appears only with the brief's hourly bar, the only one that draws gaps. Without a known condition the title carries a neutral drop, never an invented sky; at night the night icon.

A day row (tile, page, watch, Aria) describes the whole day, rain included, so its icon and its percentage cannot disagree at nine in the evening. «Oggi» in the precipitation page is that same whole day; what is left of it is «Prossime 6 ore». What is still to come is in the hours: strips, lists and charts start from the hour in progress. The forecast usually stops halfway through its last day: that day is not listed anywhere (`reachEndOf`).

## Chart

- Only `FORECAST` periods enter the next-hour chart. Missing, overlapping, stale and location-mismatched intervals remain gaps.
- A solid low baseline is a known dry forecast. Dots are periods without a usable forecast. There are no filled unknown rectangles or diagonal marks.
- Rain bars encode interval accumulation. The caption identifies the largest displayed amount; chance is labeled separately and never determines bar height. A wet period without an amount remains a state indicator, not a fabricated quantity.
- Clipping an accumulation removes its amount; values are never prorated. A next-hour total is available only when every interval is known and its complete amount survives clipping. The maximum probability refers to available forecast periods; partial coverage remains explicit.
- Source resolution is shown independently of chart cadence. Fifteen-minute intervals never imply fifteen-minute meteorological timing precision. Transitions still require the existing radar policy and remain absolute windows.
- At most three clock labels mark the hour. TalkBack receives each interval, its wet/dry/unknown state, provided quantity/probability, and resolution once.

## Sources

The explicit sources control reveals provider/product type, original valid times, download times and age, effective intervals, known temporal/spatial resolution and evidence limits. The place zone is stated once; device fallback remains explicit. Future forecast evidence is included even when present assessment has no usable source. Computation time is never presented as a source update. Original timestamps stay as data and are rendered in localized short date/time form, without epoch values or repeated full zone paragraphs.

## Why temperature can exist while rain now is unverified

Inspection of the current `LocalPrecipitationEvaluator` establishes separate gates. A current temperature/condition summary may be accepted up to 30 minutes old, while rain evidence uses a 20-minute gate. A current precipitation accumulation must have a known interval no longer than 15 minutes. A non-wet weather code does not prove dry conditions. Recent minutely evidence must already have ended by the original forecast download time; a future forecast never becomes a present observation merely because its endpoint has passed. Useful fresh forecast intervals can therefore coexist with unavailable present rain. No concrete defect in these gates was established, so they were preserved.

These are source-code findings, not proof of the screenshot's exact cached inputs or of meteorological accuracy. No provider requests or device data were used for this implementation. Presentation regressions cover unavailable-present/known-future separation, gaps versus zero, coverage/amount totals, clipping, overlap and stale/non-forecast exclusions. Gradle/device verification is owned by the integrating parent.
