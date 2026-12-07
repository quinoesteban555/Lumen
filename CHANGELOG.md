# Changelog

## 2.0.0

- **Four home layouts.** Spotlight and Shelf (Selene's Collection) are joined by **Library**, a PS5-style grid with the
  focused game's logo, figures and achievements over its art, and **Art Book**, slanted panels for every source, console
  and collection with its game list beside them. Settings → Home Screen → Layout shows a full-screen screenshot of each
  (X retakes it with the game you have focused).
- **A new look**: glass button glyphs, PS5-style Settings, Store, Apps (five big tiles, search on Y, categories on L2 /
  R2), notices and dropdowns, a gliding focus outline and soft fades where a list goes on.
- **Art Book** panels are all pixel art now, and its list shows each game's description, genres and place in the list.
- **Logos** are sized alike everywhere: each one's empty border is trimmed and wide, tall and thin logos weigh the same.
- **Tilt parallax**: the background art shifts a little as you tilt the device (Settings → Theme and Display → Parallax
  and Parallax strength; off with Reduce motion and Battery saver).
- **Game songs** start with their muted trailer; Confirm and Back sounds are louder and play across Lumen.
- The Store shows your theme's wallpaper by default (game art is a setting); Library shows the focused game's art.
- SteamGridDB and Steam keys save as soon as a whole key is pasted.
- Fixes: Art Book's song following the home row, cards flickering to black in Art Book and the Store, Settings jumping on
  Up from the last row, the loading screen's dim stepping, the Spotlight outline left on an opening trailer card, the
  battery's charge sweep, downloads stopping while the device sleeps.

Also in 2.0.0 (from 1.1.0, never released on its own):


- **Your own platforms.** Make platforms like "PS4" or "Switch ports" (Game options > Add to collection > New platform):
  each is a tab of its own on the home with a console icon you can change.
- **Shortcuts as games.** Any app's "Add to home screen" shortcut (Peanuts Native's Switch ports, recomps) becomes a game,
  and Apps > Y adds any app to your games.
- **Switch.** Peanuts Native and Banana Native (`.nup`, Peanuts' `.nutshell` entries) and Eden or Eden Duo (`.nsp`,
  `.xci`) play your `switch` ROMs folder.
- **RomM.** Settings > Game sources > RomM server: your RomM library shows in Emulators, and Install downloads a game into
  your ROMs folder.
- **Artemis** works in place of Moonlight.
- **Emulators** get a filter per console on L2 / R2.
- **PC games through Vibepollo**: Playnite's games and games in the PC's own folders (standalone games and emulators)
  are added for you; double-Home over a stream opens the quick panel instead of ending it; ending a game closes it on the
  PC too.
- **Achievements** for any game also sold on Steam (a PC or Android one), and the achievements block beside Spotlight's
  buttons.
- **Art** as Selene's: square tiles from SteamGridDB (Next square art in Game options > Metadata source), official covers,
  logos and key art before community art, English art and trailers first. A SteamGridDB key is now part of the setup.
- **Your own wallpaper**: Settings > Theme and Display > Choose a picture.
- Downloads keep going while the device sleeps, with a progress bar in Settings; "Installed games only" downloads art just
  for games you have installed.
- GameNative: Install types the game's name into GameNative's search; installed games are checked again weekly.
- Lumen follows the system's auto-rotate setting.
- Fixes: the sources showing again right after a filter change, Settings' title and last group no longer cut, the full game
  name beside Spotlight's tile, the Store's tabs in Lumen's style.

## 1.0.0 (first public release)

The first release of Lumen for the AYN Odin 3 and Odin 3 Portal.

- Selene's Spotlight and Collection home views, with a live crossfade between them (Select).
- One library for Android, GameNative, DroidDeck, Moonlight and emulator games: L1 / R1 switch sources (each with its
  app's own logo), L2 / R2 filter.
- Automatic artwork, game details, screenshots and trailers from Steam, IGDB (through Playnite's service), RAWG and SteamGridDB, with no key needed.
- Double-Home pause and resume, a loading cover over launches, and clear messages when a game can't start.
- Spotlight cards: Captures, Activity, Surprise me, News and Store. Y on a card moves it along the row (A drops it,
  B puts it back), and the order stays.
- A profile menu under the signed-in profile's avatar in the top bar (Up from the row): Switch profile, Edit profile and
  Achievements (Steam, by QR sign-in, and RetroAchievements for ROMs).
- Your own collections, and four ways to sort Collection.
- The Steam QR sign-in now renews itself through Steam's browser sign-in, so achievements and owned games stay up to
  date with a private Steam profile too. One QR sign-in lasts about six months: two weeks before it runs out, Lumen says
  by when to sign in again, and the Steam account row offers it.
- Your own Steam Web API key (Settings > Users and Accounts, under the Steam account) is the fallback for a public profile when Steam
  won't renew the sign-in. The achievements screens say when your Steam game details are private.
- PC streaming (Settings > Game sources): Lumen finds your Sunshine or Apollo PC, imports its games and keeps them in
  sync, launches them in Moonlight straight into the game, shows "PC offline" when the PC is off, and can add the Steam
  games you've played to the PC. The host's certificate is pinned on first login.
- Pick the emulator for each system or game, and import favourites and hidden games from ES-DE.
- Kids' profiles with chosen games, a daily play-time limit and a parent's PIN.
- Hold Home in a game for the quick panel: play time today (and a kids' profile's time left), Screenshot (saved to
  Captures), volume, brightness, auto-brightness, Do Not Disturb, Wi-Fi and Bluetooth status, the notification shade,
  PULSE, and Close game in any system language.
- Profiles, themes, wallpapers, Selene's sounds and music, a 24-hour clock, and a passthrough-charging battery indicator.
- Touch support on every screen, text size and high contrast.
- Report a problem (Settings > System > Help) copies the details a bug report needs, with nothing personal in it.
- In-app update check against this repository's releases.
- Light on the device: memory stays flat while browsing, one trailer player is reused for every game, trailers play at
  720p, and video, image caches and timers are released while a game is in front.
- Layouts checked at 720p, 4:3, 16:10 and 20:9 and with Android's font size at 130 %.
- Lumen's data stays out of cloud backup, and problem reports leave out keys, network names and folder paths.
