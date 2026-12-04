# Upstream source

Vendored from [Lakris2407/herdr-mods](https://github.com/Lakris2407/herdr-mods/tree/612d5e8fc8117db8a75f457b2f0ba48f50550626/quota/mods/system) at revision `612d5e8fc8117db8a75f457b2f0ba48f50550626`. See `LICENSE` for the MIT notice. Local changes: the Activity Monitor action is restricted to the local macOS host; `init` reads no load under `herdr-app check` (`checking()`); the timers skip their reads while `window()?.visible` is false, and `render` reads once when the window shows again.
