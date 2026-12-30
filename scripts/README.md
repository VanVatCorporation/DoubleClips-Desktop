# Scripts

| Script | What it does |
|---|---|
| [`mcp_cloud_chat.py`](mcp_cloud_chat.py) | Chat with an AI that edits the project open in OpenEditz. The AI can run on your computer or in the cloud. |
| [`get-ffmpeg.sh`](get-ffmpeg.sh) | Downloads FFmpeg for the desktop app (Mac and Windows). |
| [`build-universal-installer.sh`](build-universal-installer.sh) | Builds the Mac installer. |

## Edit with an AI on your own computer

OpenEditz has a built-in MCP server: a list of tools an AI can use to read and edit your project. `mcp_cloud_chat.py` connects it to a model you run with [llama.cpp](https://github.com/ggml-org/llama.cpp), so the chat and your project stay on your computer.

```mermaid
flowchart LR
    You(["You"]) <-->|chat| Script["mcp_cloud_chat.py"]
    Script <-->|"port 8080"| Model["Your model<br/>(llama-server)"]
    Script <-->|"port 17641"| App["OpenEditz<br/>(MCP server)"]
    App --> Timeline["Your timeline"]
```

The model picks a tool, the script runs it in the app, and the result goes back to the model.

### What you need

- OpenEditz for desktop
- Python 3 (nothing else to install)
- llama.cpp (on a Mac: `brew install llama.cpp`)
- A `.gguf` model that supports **tool calling**, with room for a context of 32,768 tokens

### 1. Start the model

```bash
llama-server -m /path/to/your-model.gguf --jinja -c 32768 --port 8080
```

Leave this window open. `--jinja` turns on tool calling (newer versions have it on already). The tools alone take about 10,000 tokens, so a smaller context runs out quickly.

### 2. Turn on MCP in OpenEditz

Open a **new project** to try this in, not one you care about. Then go to **Settings > AI (MCP)**:

1. Turn on **Let AI apps work with your project**.
2. Keep **Allow AI to change the project** on.
3. Turn on **Let AI see your media files** if it should use your pictures and videos.
4. Press **Copy token**.

### 3. Start the chat

From the `desktop` folder:

```bash
python3 scripts/mcp_cloud_chat.py llama
```

Paste the token when it asks (it stays hidden), then allow **Cloud chat (llama)** in the app.

| Type | To |
|---|---|
| `/new` | start over with an empty chat (your timeline stays) |
| an empty line | quit |

| Option | What it does |
|---|---|
| `--port 8081` | uses another port for llama-server |
| `--read-only` | lets the AI look, but not change anything |

### Your first video

Import two pictures, then send these one at a time, with your own file names:

1. `Put sunset.png on the timeline at 0 seconds for 3 seconds, then ocean.png right after it at 3 seconds for 3 seconds, on the same track.`
2. `Call get_timeline. Then call set_transition with only the id of the sunset.png clip, style "fade", duration 1.`
3. `Add the text "My first offline video" from 0 to 6 seconds on a new track.`
4. `Call list_animations, then give that text clip an in animation.`

Then export from the app.

### Tips for small models

These come from trying a 2.6B model (LFM2.5, 8-bit), which used about 3.3 GB of memory.

- **Ask for one step at a time**, with exact file names and times. "Make me a nice short video" gave a mess.
- **For a transition, name only the first clip.** The transition goes between it and the next one.
- **Type `/new` every few requests.** Lists of transitions and animations are long and fill the model's memory.
- **Undo mistakes** in the app with Cmd+Z or Ctrl+Z.

### What isn't offline

Captions and translation run on our server and use compute points. The app asks you before it starts them, and before it imports or exports files.

### If it doesn't work

| Problem | Try |
|---|---|
| "Cannot reach the app" | Open OpenEditz and check that AI (MCP) is on in Settings. |
| "Cannot reach http://127.0.0.1:8080" | Start `llama-server`, or pass its port with `--port`. |
| The model talks but changes nothing | Check that it supports tool calling and that you started it with `--jinja`. |
| It gets confused or repeats itself | Type `/new` and ask for a smaller step. |

## Use a cloud model instead

```bash
python3 scripts/mcp_cloud_chat.py groq
```

`groq`, `openrouter`, `nvidia` and `gemini` work too. Each asks for your own API key and never saves it. What the tools return, such as clip names and caption text, is sent to the provider you pick.
