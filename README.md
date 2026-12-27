# OpenHands Android

A native Android client for [All Hands](https://app.all-hands.dev/), built with Kotlin and Jetpack Compose. The interface is designed around a familiar chat list and conversation view; it does not embed the website in a WebView.

## Features

- Connect to an All Hands-compatible cloud endpoint with a bearer/API token.
- Browse and create conversations.
- Read conversation history and send messages from a native chat UI.
- Attach up to 10 files (20 MB each) to an active conversation; files are uploaded to that conversation's runtime workspace.
- Long-press a message to copy its text.
- Use the chat menu to start a conversation, refresh the inbox, or open connection settings.
- Animated attachment controls and message bubbles.
- Store the bearer token encrypted with Android Keystore (AES/GCM).
- Refresh active chat history periodically.

## API usage

The client uses the cloud and runtime APIs used by the All Hands web client:

- `GET /api/v1/app-conversations/search`
- `POST /api/v1/app-conversations`
- `GET /api/v1/app-conversations/start-tasks?ids=...`
- `GET /api/v1/conversation/{id}/events/search`
- `POST {conversation_url}/events?run=true` with `X-Session-API-Key`
- `GET {conversation_url}/api/conversations/{id}` and `GET {conversation_url}/api/file/home` to locate the active runtime workspace
- `POST {conversation_url}/api/file/upload?path=...` as multipart form data with `X-Session-API-Key`

The API host defaults to `https://app.all-hands.dev`. A bearer/API token with access to that service is required; the app does not collect an All Hands password or implement OAuth. Runtime session keys are obtained from the conversation API and used only for that conversation's runtime requests. File selection is available in an existing conversation with an active runtime; selected files are sent with the next message.

## Build

Open the project in Android Studio, or run:

```shell
./gradlew assembleDebug
```

Minimum Android version: Android 8.0 (API 26).

## APK releases

Push a `v*` tag (for example `v1.0.0`) to build the installable debug APK and publish it as a GitHub Release. Pushes to `main` and manual workflow runs also upload the APK as a workflow artifact. The APK uses Android's standard debug signing key and is intended for direct testing and installation, not Play Store distribution.

The authenticated emulator smoke test reads `OPENHANDS_API_KEY` from GitHub Actions secrets. It signs in, loads the conversation list, and opens an existing conversation; it does not create conversations or send messages. The token is not printed in workflow logs.
