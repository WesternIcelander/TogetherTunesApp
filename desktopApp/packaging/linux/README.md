# Linux packaging resources

jpackage's resource folder for `:desktopApp:packageLinuxDeb` / `packageLinuxRpm` (PLAN.md A11). Files here replace
jpackage's own templates of the same name; the upper-case words are jpackage's placeholders.

- `TogetherTunes.desktop`: the menu entry (`<launcher name>.desktop`; installed as `togethertunes-TogetherTunes.desktop`). Unlike jpackage's
  own, it registers the `togethertunes:` scheme (`MimeType=x-scheme-handler/togethertunes;`, `Exec=… %u`, so the link
  is passed to the launcher, which hands it to a running app), and names the window class for docks and task bars.
  The package's install script (`xdg-desktop-menu install`) puts it in the menu and updates the scheme handlers.
