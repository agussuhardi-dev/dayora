# Frontend

The Today session confirmation uses a four-second excerpt and a poster frame from Samer Daboul's hourglass clip. [Source video](https://www.pexels.com/video/close-up-view-of-a-sand-timer-1196530/) · [Pexels license](https://www.pexels.com/license/)

Activity loads saved application icons through `/api/activity/icons`. Android and the macOS agent can sync native application icons. The web frontend uses `/api/activity/site-icons/{domain}` to retrieve site favicons cached by the backend. Bundled application assets and Material icons provide fallbacks. The fallback files in `public/icons/activity` come from the official Google Play listings identified by their package filenames. [YouTube on Google Play](https://play.google.com/store/apps/details?id=com.google.android.youtube)

This project was generated using [Angular CLI](https://github.com/angular/angular-cli) version 22.2.6.

## Development server

To start a local development server, run:

```bash
ng serve
```

Once the server is running, open your browser and navigate to `http://localhost:4200/`. The application will automatically reload whenever you modify any of the source files.

## Code scaffolding

Angular CLI includes powerful code scaffolding tools. To generate a new component, run:

```bash
ng generate component component-name
```

For a complete list of available schematics (such as `components`, `directives`, or `pipes`), run:

```bash
ng generate --help
```

## Building

To build the project run:

```bash
ng build
```

This will compile your project and store the build artifacts in the `dist/` directory. By default, the production build optimizes your application for performance and speed.

## Running unit tests

To execute unit tests with the [Vitest](https://vitest.dev/) test runner, use the following command:

```bash
ng test
```

## Running end-to-end tests

For end-to-end (e2e) testing, run:

```bash
ng e2e
```

Angular CLI does not come with an end-to-end testing framework by default. You can choose one that suits your needs.

## Additional Resources

For more information on using the Angular CLI, including detailed command references, visit the [Angular CLI Overview and Command Reference](https://angular.dev/tools/cli) page.

Web page headers also use locally bundled photos from [Adrian Newell](https://www.pexels.com/photo/fog-over-mountains-and-forest-9725979/) and [Angela Roma](https://www.pexels.com/photo/stationery-near-plant-and-cup-7319184/) under the [Pexels license](https://www.pexels.com/license/).

## Emoji Habit

Pemilih emoji memuat katalog lokal saat dibuka. Katalog berisi karakter Unicode Emoji 17.0 dari [Emojibase 17.0.0](https://emojibase.dev/docs/datasets/) dengan kata kunci Inggris dan tambahan kata kunci Indonesia dari [Unicode CLDR 48](https://github.com/unicode-org/cldr/tree/release-48/common/annotations). Lisensi disertakan di `public/emoji`. Tampilan emoji mengikuti font perangkat.
