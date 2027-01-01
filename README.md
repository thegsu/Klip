# Sona

**Sona** is a lightweight, all-in-one music downloader and offline audio player. Paste any YouTube music video link, choose your preferred audio quality, and save it directly as an MP3 to your device. Every downloaded track automatically syncs to the built-in **Songs** library for seamless listening—complete with background playback and smart queue management.

---

## ✨ Features

* **YouTube to MP3 Downloader:** Paste any YouTube video or music link to extract and download audio directly in `.mp3` format.
* **Flexible Audio Quality:** Choose between **High**, **Clear**, and **Low** bitrate options to balance sound fidelity and storage space.
* **Auto-Syncing Songs Library:** Downloaded tracks automatically appear inside the **Songs** tab—no manual scanning or refreshing required.
* **Background & Out-of-App Playback:** Keep your music playing with your screen locked or while switching between other apps, complete with lock-screen media controls.
* **Smart Playback:** Intelligent playback controls including seamless queue transitions, shuffle, repeat modes, and uninterrupted listening.
* **Custom Download Directory:** Manually choose and change your preferred local storage folder for saved MP3 files at any time.

---

## 📱 How It Works

1. **Copy & Paste:** Copy the link of any music video from YouTube and paste it into Sona's download bar.
2. **Select Quality:** Pick your desired output quality (**High**, **Clear**, or **Low**).
3. **Download as MP3:** Sona converts and saves the audio file straight to your chosen download folder.
4. **Listen Instantly:** Head over to the **Songs** tab—your track is already there, ready for in-app or background playback.

---

## ⚙️ Tech Stack

> *Note: Update this section to match your exact implementation.*

* **Platform:** Android / Mobile
* **Language:** Kotlin / Java *(or update as applicable)*
* **Audio Engine & Background Service:** MediaSession / ExoPlayer / Foreground Media Service
* **Extraction & Conversion:** `yt-dlp` / `FFmpeg` *(or update with your backend/extraction library)*

---

## 🚀 Getting Started

### Prerequisites

* Android Studio (Latest Version) or required build environment
* Android SDK 24+ (or your minimum supported target)
* Storage & Foreground Service permissions enabled

### Installation

1. **Clone the repository**
   ```bash
   git clone https://github.com/thegsu/sona.git
   ```

2. **Open the project**
   Open the cloned `sona` directory in Android Studio (or your preferred IDE).

3. **Sync dependencies**
   Let Gradle sync and download all required packages.

4. **Build & Run**
   Connect your device via USB debugging or launch an emulator, then click **Run**.

---

## 📂 Storage & Permissions

To function smoothly, **Sona** requires the following permissions:

* **Internet Access:** To fetch video metadata and stream/download audio.
* **Storage / Media Audio Access:** To save MP3 files to your custom download folder and display them in the **Songs** library.
* **Foreground Service / Notifications:** To sustain out-of-app background playback and display media controls.

---

## 🗺️ Roadmap

* [ ] Playlist creation and custom folders inside the Songs tab
* [ ] Built-in equalizer and bass boost controls
* [ ] Batch playlist downloading
* [ ] ID3 tag and album art editor
* [ ] Sleep timer

---

## ⚠️ Disclaimer

Sona is intended for personal, non-commercial use only. Please respect YouTube's Terms of Service and copyright laws in your region when downloading content. Users are solely responsible for the media they download.

---

## 📄 License

This project is licensed under the MIT License — see the [LICENSE](LICENSE) file for details.
