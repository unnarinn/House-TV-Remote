# Design

The app's icons, logo and font, and the screenshots for the main README.

Android does not read SVG files, so the app has a copy of each icon and of the logo, as a vector drawable, in
`android/app/src/main/res/drawable`. The logo's copies are drawn on 150 x 150 instead of 100 x 100, because Android cuts off
the edges of an icon. The font's copy is `android/app/src/main/res/font/instrument_sans.ttf`. After changing one here, change
its copy too.
