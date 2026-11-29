# ShopAssist AI

AI-powered e-commerce customer support assistant with Google Gemini and live multi-store product price comparison.

## Automatic price-drop alerts

Price alerts use SerpApi's Google Shopping search results. Gemini does not monitor retailer prices in the background. The app checks each alert every 24 hours by default and supports up to seven alerts in this local setup.

1. Create a SerpApi key at <https://serpapi.com/>.
2. Add `SERPAPI_API_KEY=your_key` to your private `.env` file. Keep the existing `GEMINI_API_KEY` there; do not replace it.
3. Install dependencies with `python -m pip install -r requirements.txt`.
4. Restart ShopAssist with `python backend.py`.
5. Open **Compare prices**, enter a product name, select a store (or Any store), enter your target price, and click **Start alert**.
6. Use **Enable browser notifications** if you want a desktop notification when the target is reached.

The Flask process must keep running for scheduled checks. The browser page must remain open for browser notifications; alerts are also shown in the page when revisited. Search results can match a different model or variant, so confirm the listing before buying. Provider usage limits and billing depend on your SerpApi plan. Seven daily alerts require about 217 searches in a 31-day month, before manual checks or retries.

See `.env.example` for variable names. It contains placeholders only; do not copy a real key into that file.

## Android Application (Production-Ready)

The ShopAssist AI Android mobile application provides a reliable, native Android shell with modern Material 3 styling, integrated branding, pull-to-refresh, live connection monitoring, and error recovery.

### Features
- **Native Material Shell**: Integrated brand header with live connection status dot (Connected, Connecting, Offline), progress bar, and Swipe-to-Refresh.
- **Server Configuration & Connection Testing**: In-app settings dialog with quick presets (`10.0.2.2:5000` for Android emulator, local Wi-Fi IP, custom HTTPS) and an integrated "Test Connection" ping tool with latency measurement.
- **Offline & Disconnection Recovery**: Built-in native error card with troubleshooting checklist, Retry button, and Server Settings access.
- **Secure Architecture**: All Gemini AI and SerpApi secret keys remain strictly on the Flask backend server. The Android APK contains zero credentials or tokens.
- **Safe External Navigation**: Product searches, official support links (Amazon, Flipkart, Myntra, etc.) and external shopping offers safely open in the user's external browser, keeping the app intact.
- **Modern Lifecycle & Back-Press Protection**: Android 14/15 back-gesture handling (`OnBackPressedDispatcher`) with double-tap exit confirmation to prevent accidental app closure.

### Running Backend for Android Mobile Access
1. Find your PC's Wi-Fi IPv4 address by running `ipconfig` in PowerShell (e.g. `192.168.1.25`).
2. Run the backend allowing local network connections:
   ```powershell
   $env:SHOPASSIST_HOST="0.0.0.0"
   python backend.py
   ```
   *(Ensure Windows Firewall allows Python on Private networks).*
3. Open the ShopAssist AI app on your device, tap the Server Settings icon (or prompt), enter `http://<your-PC-IPv4-address>:5000`, test the connection, and tap **Save & Connect**.

### Building Installable APKs & App Bundle
To build all Android targets from PowerShell:
```powershell
powershell -ExecutionPolicy Bypass -File .\android\build-apk.ps1 -BuildType all
```
Or run Gradle directly:
- **Debug APK**: `.\android\gradlew.bat -p android assembleDebug`  
  Path: `android/app/build/outputs/apk/debug/app-debug.apk`
- **Signed Release APK**: `.\android\gradlew.bat -p android assembleRelease`  
  Path: `android/app/build/outputs/apk/release/app-release.apk`
- **Android App Bundle (AAB)**: `.\android\gradlew.bat -p android bundleRelease`  
  Path: `android/app/build/outputs/bundle/release/app-release.aab`
