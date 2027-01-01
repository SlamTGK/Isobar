![Isobar — weather for Android. Example weekly chart](docs/isobar.svg)

[Русский](README.md) · **English**

# Isobar

**An Android weather app with interactive charts and forecast verification against observations.** See up to 15 days on one screen, with a continuous line connecting daytime highs and the following overnight lows. Double-tap a date to open its hourly forecast. Add wind and gusts, overlay another model, or see what changed since the previous update.

Enable forecast verification to save forecasts in advance and later compare them with weather station measurements or your own diary. Keep your preferred model or try automatic selection and see whether it reduced forecast error for the same hours.

**[Download APK](https://github.com/SlamTGK/Isobar/releases/latest)** · [What’s new in 1.5 (Russian)](docs/changes-1.5.md) · [User guide (Russian)](docs/help/README.md) · [4PDA](https://4pda.to/forum/index.php?showtopic=1132625)

Android 8.0+ · Russian interface · no ads or account required · [MIT-licensed source code](LICENSE)

| Up to 15 days on one screen | Hourly forecast for a selected date | Verification against observations |
|:---:|:---:|:---:|
| <img src="docs/screenshots/days.png" alt="Daytime highs and overnight lows in the demo forecast" width="260"> | <img src="docs/screenshots/hours.png" alt="Hourly demo forecast with wind and gusts" width="260"> | <img src="docs/screenshots/accuracy.png" alt="Forecast verification for a test city" width="260"> |

Isobar 1.5 running on an emulator: fictional weather on the first two screens and an archived +24-hour comparison for Helsinki on the third.

## Features

### Forecasts and charts

- **6–72 hours or 5–15 days with no horizontal scrolling.** Seven temperature layouts: a continuous line, separate day and night lines with optional offsets, and layouts combining current conditions, hours and days. Tap or drag across a chart to change the summary time. Open the hourly forecast for a date and return to the same day.
- **16 chart metrics:** temperature, pressure, wind, humidity, precipitation amount and probability, cloud cover, UV, dew point, visibility, new snowfall and snow depth, surface soil temperature, lunar illumination, daylight duration, and how much the temperature forecast changed across runs. The last metric requires saved history.
- **Three ways to compare:** pin charts with a shared cursor, overlay a second model on the same scale, or add up to two subtle metric lines to the active chart. The line options are wind, gusts, pressure, humidity, cloud cover, precipitation probability and amount, dew point, visibility and UV.
- **Chart details.** Feels-like temperature, comparison with the previous day, pressure changes over 3, 6 and 12 hours, precipitation types, fog and strong sustained winds. Highlight extremes and freezing-point crossings, group identical temperature labels, shade nighttime and show daylight on hourly charts, pinch to zoom, or go full screen in landscape.
- **What changed and where models disagree.** A dotted line shows the previous update of your default model. A band shows the range of recent forecasts and a yellow diamond marks a spread above 5 °C. Temperature sources, frost, wind, thunderstorms and freezing precipitation markers, and thaw-to-refreeze highlighting are separate options. The band is a model range, with no guarantee that the observed temperature will fall inside it.

[Charts and layers (Russian)](docs/help/guide.md)

### Models, observations and automatic selection

Choose from **Open-Meteo** (the provider’s automatic selection), **GFS, ECMWF IFS, ICON, GEM, ARPEGE and MET.no**. Compare forecasts for the same hour or day and check when each was fetched and how far ahead it goes. The default model is set separately; the actual source can vary by lead time and metric.

| Mode | How the forecast is produced |
|---|---|
| **Regular forecast** | Uses your default model. You can verify forecasts without turning on automatic selection. |
| **Best model** | With enough data, uses the forecast from a model with a consistent temperature advantage at the relevant lead time. |
| **Combined forecast** | Can use different models for temperature, sky conditions, wind and precipitation. |
| **Smart Forecast** · experimental | Blends temperatures from several verified models using weights. Other metrics follow the Combined forecast rules. |

- **Weather station, diary, or both.** The METAR observation is shown separately from estimated conditions at your location. Record temperature, wind, sky conditions, precipitation and other phenomena in the diary. With enough measurements, you can apply a temperature correction based on your own thermometer.
- **Verify individual models.** See rankings, the share within your chosen tolerance, temperature and wind errors, scores for sky conditions and precipitation, forecast-versus-observed charts, and daily mean error. A +24/+48-hour archive is available for some models while your phone builds its own history.
- **Check whether automatic selection helped.** The Benefit tab compares saved forecasts with your default model for matching hours, including hours when selection fell back to that model. You can also assess daytime highs and overnight lows. If the data does not support selection, Isobar keeps the default forecast. Results vary by location and period.

[Set up verification and read the results (Russian)](docs/help/verification.md) · [Archive experiment (Russian)](docs/accuracy-audit-1.3.md)

### Everyday use

- **Places and summaries.** Search and save places, swipe the summary to change favourites, request approximate location on demand, and see the last downloaded forecast offline. Expand or collapse current conditions, add a daily Smart Summary, or share the forecast as an image.
- **Ten home-screen widgets:** Mini, Wind, Strip, Now, Hourly, Clock, Weekly, Chart, Two Weeks and Weather Station. Set a city, model and style per widget, and choose the period and metric where applicable.
- **24-hour alerts** for precipitation, frost, heat, wind and gusts, thunderstorms, freezing precipitation, falling pressure and freezing-point crossings. Set thresholds, background notifications, quiet hours, morning and evening summaries, status-bar temperature and extra cities. Notifications use the default model, as do widgets without a model of their own.
- **Extra data:** sunrise, sunset and daylight duration; moon phase, rise and set; snow, soil temperature and UV; optional AQI, PM2.5 and PM10, pollen, Kp index and earthquakes.
- **Appearance:** system, light, dark and AMOLED themes, palettes and custom colours, icon styles, number and chart sizes, separate row layouts for hours and days, metric and alternative units, and three style-and-unit presets.
- **Demo and backups.** Explore fictional weather offline. Transfer places and appearance with a settings backup; transfer the diary and verification history separately. Your observations and verification results stay on your device.

[Widgets, alerts and backups (Russian)](docs/help/settings.md) · [Privacy policy (Russian)](PRIVACY.md)

## Quick start

1. Download the APK from the [latest release](https://github.com/SlamTGK/Isobar/releases/latest). Install it over the previous official version to retain your data. If switching from a debug build, first export [your settings and history](docs/help/settings.md#как-перенести-данные): the builds use different signatures.
2. Tap the city name to choose a place or turn on **Деморежим** (Demo mode) in settings. Tap the active **Часы** (Hours) or **Дни** (Days) tab again to change the range.
3. To check forecasts against observations, tap **Точность прогнозов → Включить** (Forecast accuracy → Enable) below the chart. You can start with the Regular forecast and turn on automatic selection later.

## Data and development

Forecasts and place search: [Open-Meteo](https://open-meteo.com/) ([CC BY 4.0](https://creativecommons.org/licenses/by/4.0/), [service terms](https://open-meteo.com/en/terms)). Station observations: [NOAA Aviation Weather Center](https://aviationweather.gov/data/api/). See the [privacy policy](PRIVACY.md) for the other services and the data they receive. The app does not rely on its own weather server.

Kotlin · Jetpack Compose · Canvas. Build with JDK 17 and Android SDK Platform 35. Set `ANDROID_HOME` or `sdk.dir` in `local.properties`, then run `sh gradlew assembleDebug testDebugUnitTest` (Windows: `.\gradlew.bat assembleDebug testDebugUnitTest`). Find the APK in `app/build/outputs/apk/debug/`. `assembleRelease` produces an unsigned APK.

[Contributing](CONTRIBUTING.md) · [Builds, signing and checksums](docs/release.md) · [Report an issue](https://github.com/SlamTGK/Isobar/issues/new/choose) · [Telegram @slamtgk](https://t.me/slamtgk)
