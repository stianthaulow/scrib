# Scrib

A simple text workspace for Android. Copy messy text in, clean it up, copy out what you need, with shortcut keys and arrow key helpers to simplify precise selection.

Works well for things like extracting a phone number from a wall of text: share to Scrib, tap the number, copy.

## Features

- **Share target**: receive text directly from any app, trailing URLs and surrounding quotation marks stripped automatically
- **Clipboard actions**: replace note content from clipboard, or swipe up off the Replace button to append; cut or copy selection or full text in one tap
- **Share out**: swipe up off the Copy button, or press Ctrl+Shift+S, to send the selection or full text to another app
- **Word selection**: select the word at the cursor in one tap, or swipe up off the button for the whole line
- **Cursor navigation**: move left, right, up, down via bottom bar buttons
- **Move lines**: swipe up off the Up button, or down off Down, to shift the current line
- **Quick Settings tile**: send clipboard text to the note straight from the shade
- **Button previews**: hold a bar button to see what it does before letting go
- **Persistent**: note and full undo history survive app restarts
- **Clear history**: swipe down off the Clear button to remove all undo and redo steps, keeping the note


<img src="docs/mockup-with-keyboard.png" alt="Scrib app screenshot" width="300" style="margin-top: 20px">

## Install

[F-Droid](https://f-droid.org/packages/dev.thaulow.scrib/), or grab the APK from [releases](https://github.com/stianthaulow/scrib/releases/latest).

## Requirements

Android 7.0 (API 24) or higher.

## Build

```bash
./gradlew assembleDebug
```

## License

Licensed under the [Apache License 2.0](LICENSE).
