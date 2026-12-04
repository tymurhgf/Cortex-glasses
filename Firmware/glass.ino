#include "esp_camera.h"
#include <WiFi.h>
#include <HTTPClient.h>
#include "driver/i2s.h"
#include <NimBLEDevice.h> 

const char* ssid       = "Smart Glasses";
const char* password   = "cortex-smart-glasses";
const uint16_t serverPort = 5000;
String serverBase = "";

const unsigned long HEARTBEAT_INTERVAL_MS = 60000;
unsigned long lastHeartbeatMs = 0;

#define PWDN_GPIO_NUM     -1
#define RESET_GPIO_NUM    -1
#define XCLK_GPIO_NUM     15
#define SIOD_GPIO_NUM      4
#define SIOC_GPIO_NUM      5
#define Y9_GPIO_NUM       16
#define Y8_GPIO_NUM       17
#define Y7_GPIO_NUM       18
#define Y6_GPIO_NUM       12
#define Y5_GPIO_NUM       10
#define Y4_GPIO_NUM        8
#define Y3_GPIO_NUM        9
#define Y2_GPIO_NUM       11
#define VSYNC_GPIO_NUM     6
#define HREF_GPIO_NUM      7
#define PCLK_GPIO_NUM     13

#define BLE_TARGET_ADDRESS "2a:07:98:33:f6:6b"
#define BLE_RECONNECT_INTERVAL_MS 5000

#define MIC_SCK_PIN 38
#define MIC_WS_PIN  39
#define MIC_SD_PIN  40

#define SPK_BCLK_PIN 41
#define SPK_LRC_PIN  47
#define SPK_DIN_PIN  14 

#define I2S_MIC_PORT   I2S_NUM_0
#define I2S_SPK_PORT   I2S_NUM_1
#define SAMPLE_RATE    16000

enum ButtonEvent { EV_NONE, EV_SHORT, EV_LONG };

bool buttonWasPressed = false;
unsigned long pressStartMs = 0;
unsigned long lastReleaseMs = 0;
bool longPressFired = false;

const unsigned long DEBOUNCE_MS     = 40;
const unsigned long LONG_PRESS_MS   = 1200;
const unsigned long BLE_STUCK_TIMEOUT_MS = 4000;

NimBLEClient* bleClient = nullptr;
volatile bool bleConnected = false;
volatile bool bleButtonPressed = false; 
volatile unsigned long lastBleReportMs = 0;
unsigned long lastBleReconnectAttempt = 0;
bool bleScanInProgress = false;
NimBLEAdvertisedDevice* bleFoundDevice = nullptr;

class BleScanCallbacks : public NimBLEScanCallbacks {
  void onResult(const NimBLEAdvertisedDevice* dev) override {
    bool matchByAddress = (strlen(BLE_TARGET_ADDRESS) > 0 &&
                            dev->getAddress().toString() == String(BLE_TARGET_ADDRESS).c_str());
    bool matchByService = (strlen(BLE_TARGET_ADDRESS) == 0 &&
                            dev->isAdvertisingService(NimBLEUUID((uint16_t)0x1812)));
    if (matchByAddress || matchByService) {
      bleFoundDevice = new NimBLEAdvertisedDevice(*dev);
      NimBLEDevice::getScan()->stop();
    }
  }
};

class BleClientCallbacks : public NimBLEClientCallbacks {
  void onConnect(NimBLEClient* client) override {
    bleConnected = true;
    Serial.println("BLE-кнопка підключена.");
  }
  void onDisconnect(NimBLEClient* client, int reason) override {
    bleConnected = false;
    bleButtonPressed = false;
    Serial.println("BLE-кнопка відключена, спробую перепідключитись.");
  }
};

void bleNotifyCallback(NimBLERemoteCharacteristic* chr, uint8_t* data, size_t len, bool isNotify) {
  bool anyNonZero = false;
  for (size_t i = 0; i < len; i++) {
    if (data[i] != 0) { anyNonZero = true; break; }
  }

  Serial.printf("BLE звіт (%u байт, натиснуто=%d): ", (unsigned)len, anyNonZero);
  for (size_t i = 0; i < len; i++) Serial.printf("%02X ", data[i]);
  Serial.println();

  bleButtonPressed = anyNonZero;
  lastBleReportMs = millis();
}

BleScanCallbacks bleScanCallbacks;

void bleStartScan() {
  if (bleScanInProgress) return;
  bleScanInProgress = true;
  if (bleFoundDevice) {
    delete bleFoundDevice;
    bleFoundDevice = nullptr;
  }
  NimBLEScan* scan = NimBLEDevice::getScan();
  scan->setScanCallbacks(&bleScanCallbacks, false);
  scan->setActiveScan(true);
  Serial.println("Шукаю BLE-кнопку...");
  scan->start(4000, false);
}


void bleTryConnect() {
  if (!bleFoundDevice) { bleScanInProgress = false; return; }

  if (!bleClient) {
    bleClient = NimBLEDevice::createClient();
    bleClient->setClientCallbacks(new BleClientCallbacks(), false);
  }

  Serial.println("Підключаюсь до BLE-кнопки...");
  if (bleClient->connect(bleFoundDevice)) {
    NimBLERemoteService* hidService = bleClient->getService(NimBLEUUID((uint16_t)0x1812));
    if (hidService) {
      auto characteristics = hidService->getCharacteristics(true);
      for (auto& chr : characteristics) {
        if (chr->canNotify()) {
          chr->subscribe(true, bleNotifyCallback);
        }
      }
    } else {
      Serial.println("HID-сервіс не знайдено у підключеного пристрою.");
    }
  } else {
    Serial.println("Не вдалось підключитись до BLE-кнопки.");
  }
  bleScanInProgress = false;
}

void initBLE() {
  NimBLEDevice::init("");
  bleStartScan();
}

void setup() {
  Serial.begin(115200);
  delay(300);

  bool cameraOk = initCamera();
  if (!cameraOk) {
    Serial.println("Камера не запустилась!");
  }
  initMicI2S();
  initSpeakerI2S();
  connectWiFi();
  initBLE();

  Serial.println("Система готова.");
  beep(880, 150);
  beep(1200, 150);

  if (!sayText("Вітаю! Окуляри для незрячих готові до роботи.")) {
    Serial.println("Не вдалося озвучити привітання (перевірте Wi-Fi/сервер).");
    beep(300, 500);
  }

  if (!cameraOk) {
    sayText("Увага! Камера не підключена. Функції з фото не працюватимуть.");
  }
}

void loop() {
  ButtonEvent ev = pollButton();

  switch (ev) {
    case EV_SHORT:
      Serial.println("-> Голосова команда");
      sayText("Слухаю");
      actionVoiceCommand();
      break;
    case EV_LONG:
      Serial.println("-> Режим: повідомлення родичу");
      sayText("Повідомлення родичу");
      actionMessageRelative();
      break;
    default:
      break;
  }

  if (WiFi.status() != WL_CONNECTED) {
    connectWiFi();
  }

  if (!buttonWasPressed && millis() - lastHeartbeatMs > HEARTBEAT_INTERVAL_MS) {
    lastHeartbeatMs = millis();
    heartbeat();
  }

  if (!bleConnected && !bleScanInProgress &&
      millis() - lastBleReconnectAttempt > BLE_RECONNECT_INTERVAL_MS) {
    lastBleReconnectAttempt = millis();
    bleStartScan();
  }
  if (bleFoundDevice && !bleConnected) {
    bleTryConnect();
  }
}

bool isButtonPressed() {
  if (bleButtonPressed && (millis() - lastBleReportMs > BLE_STUCK_TIMEOUT_MS)) {
    Serial.println("BLE-кнопка застрягла в 'натиснуто' - примусово скидаю.");
    bleButtonPressed = false;
  }
  return bleButtonPressed;
}

ButtonEvent pollButton() {
  bool pressedNow = isButtonPressed();
  unsigned long now = millis();
  ButtonEvent result = EV_NONE;

  if (pressedNow && !buttonWasPressed) {
    if (now - lastReleaseMs > DEBOUNCE_MS) {
      pressStartMs = now;
      buttonWasPressed = true;
      longPressFired = false;
      Serial.println("[кнопка] press start");
    }
  } else if (pressedNow && buttonWasPressed) {
    if (!longPressFired && (now - pressStartMs >= LONG_PRESS_MS)) {
      longPressFired = true;
      result = EV_LONG;
      Serial.println("[кнопка] LONG PRESS зафіксовано");
    }
  } else if (!pressedNow && buttonWasPressed) {
    buttonWasPressed = false;
    lastReleaseMs = now;
    unsigned long heldMs = now - pressStartMs;
    if (!longPressFired) {
      result = EV_SHORT;
      Serial.printf("[кнопка] SHORT PRESS, тривалість=%lu мс\n", heldMs);
    } else {
      Serial.println("[кнопка] release після LONG");
    }
  }

  return result;
}

void actionVoiceCommand() {
  beep(1000, 100); 
  size_t audioLen = 0;
  uint8_t* audio = recordAudioWav(4000, audioLen); 
  beep(600, 100); 

  camera_fb_t* stale = esp_camera_fb_get();
  if (stale) esp_camera_fb_return(stale);
  delay(200);

  camera_fb_t* fb = esp_camera_fb_get();
  if (!fb) {
    Serial.println("Помилка фото");
    sayText("Помилка камери.");
    if (audio) free(audio);
    return;
  }
Serial.printf("Вільна SRAM: %u байт | Вільна PSRAM: %u байт\n", ESP.getFreeHeap(), ESP.getFreePsram());

  sendMultipart("/api/command", fb, audio, audioLen, "command_audio",
                "", "", "", "");

  esp_camera_fb_return(fb);
  if (audio) free(audio);
}


void actionMessageRelative() {
  camera_fb_t* stale = esp_camera_fb_get();
  if (stale) esp_camera_fb_return(stale);
  delay(120);

  beep(1000, 100); 

  camera_fb_t* fb = esp_camera_fb_get(); 

  size_t audioLen = 0;
  uint8_t* audio = recordAudioWav(3000, audioLen); 
  beep(600, 100); 

  sendMultipart("/api/call-relative", fb, audio, audioLen, "message_audio",
                "", "", "", "");

  if (fb) esp_camera_fb_return(fb);
  if (audio) free(audio);
}

bool sayText(const String& text) {
  if (WiFi.status() != WL_CONNECTED || serverBase.length() == 0) {
    Serial.println("sayText: немає Wi-Fi");
    return false;
  }

  String boundary = "----say" + String(millis());
  String body = "--" + boundary + "\r\n";
  body += "Content-Disposition: form-data; name=\"text\"\r\n\r\n";
  body += text + "\r\n";
  body += "--" + boundary + "--\r\n";

  HTTPClient http;
  http.begin(serverBase + "/api/say");
  http.addHeader("Content-Type", "multipart/form-data; boundary=" + boundary);
  http.setTimeout(10000);

  const char* headerKeys[] = { "Content-Type" };
  http.collectHeaders(headerKeys, 1);

  int httpCode = http.POST(body);

  bool ok = false;
  if (httpCode == 200) {
    String contentType = http.header("Content-Type");
    if (contentType.indexOf("audio") >= 0) {
      ok = playWavFromStream(http);
    } else {
      Serial.println("sayText: сервер повернув не аудіо: " + http.getString());
    }
  } else {
    Serial.printf("sayText: HTTP помилка %d: %s\n", httpCode, http.getString().c_str());
  }

  http.end();
  return ok;
}

bool sendMultipart(const String& endpoint, camera_fb_t* fb,
                    const uint8_t* audioBuf, size_t audioLen, const String& audioFieldName,
                    const String& field1Name, const String& field1Value,
                    const String& field2Name, const String& field2Value) {

  if (WiFi.status() != WL_CONNECTED || serverBase.length() == 0) {
    Serial.println("Немає Wi-Fi, запит скасовано");
    return false;
  }

  String boundary = "----glasses" + String(millis());
  String head = "";
  String tail = "--" + boundary + "--\r\n";

  auto addTextField = [&](const String& name, const String& value) {
    if (name.length() == 0) return;
    head += "--" + boundary + "\r\n";
    head += "Content-Disposition: form-data; name=\"" + name + "\"\r\n\r\n";
    head += value + "\r\n";
  };
  addTextField(field1Name, field1Value);
  addTextField(field2Name, field2Value);

  bool hasImage = (fb != nullptr && fb->len > 0);
  if (hasImage) {
    head += "--" + boundary + "\r\n";
    head += "Content-Disposition: form-data; name=\"image\"; filename=\"photo.jpg\"\r\n";
    head += "Content-Type: image/jpeg\r\n\r\n";
  }

  String midTail = hasImage ? "\r\n" : "";

  String audioHead = "";
  String audioTail = "";
  bool hasAudio = (audioBuf != nullptr && audioLen > 0 && audioFieldName.length() > 0);
  if (hasAudio) {
    audioHead += "--" + boundary + "\r\n";
    audioHead += "Content-Disposition: form-data; name=\"" + audioFieldName + "\"; filename=\"audio.wav\"\r\n";
    audioHead += "Content-Type: audio/wav\r\n\r\n";
    audioTail += "\r\n";
  }

  size_t totalLen = head.length() + (hasImage ? fb->len : 0) + midTail.length()
                   + (hasAudio ? audioHead.length() + audioLen + audioTail.length() : 0)
                   + tail.length();

  uint8_t* body = (uint8_t*) ps_malloc(totalLen);
  if (!body) {
    Serial.println("Не вистачило памʼяті на тіло запиту");
    return false;
  }

  size_t offset = 0;
  memcpy(body + offset, head.c_str(), head.length()); offset += head.length();
  if (hasImage) { memcpy(body + offset, fb->buf, fb->len); offset += fb->len; }
  memcpy(body + offset, midTail.c_str(), midTail.length()); offset += midTail.length();
  if (hasAudio) {
    memcpy(body + offset, audioHead.c_str(), audioHead.length()); offset += audioHead.length();
    memcpy(body + offset, audioBuf, audioLen); offset += audioLen;
    memcpy(body + offset, audioTail.c_str(), audioTail.length()); offset += audioTail.length();
  }
  memcpy(body + offset, tail.c_str(), tail.length()); offset += tail.length();

  HTTPClient http;
  http.begin(serverBase + endpoint);
  http.addHeader("Content-Type", "multipart/form-data; boundary=" + boundary);
  http.setTimeout(20000);

  const char* headerKeys[] = { "Content-Type" };
  http.collectHeaders(headerKeys, 1);

  int httpCode = http.POST(body, totalLen);
  free(body);

  bool ok = false;
  if (httpCode == 200) {
    String contentType = http.header("Content-Type");
    if (contentType.indexOf("audio") >= 0) {
      ok = playWavFromStream(http);
    } else {
      Serial.println("Сервер повернув не аудіо (Content-Type=\"" + contentType + "\"): " + http.getString());
    }
  } else {
    Serial.printf("HTTP помилка %d: %s\n", httpCode, http.getString().c_str());
    beep(300, 400);
  }

  http.end();
  return ok;
}

void initMicI2S() {
  i2s_config_t cfg = {
    .mode = (i2s_mode_t)(I2S_MODE_MASTER | I2S_MODE_RX),
    .sample_rate = SAMPLE_RATE,
    .bits_per_sample = I2S_BITS_PER_SAMPLE_32BIT,
    .channel_format = I2S_CHANNEL_FMT_ONLY_LEFT,
    .communication_format = I2S_COMM_FORMAT_STAND_I2S,
    .intr_alloc_flags = ESP_INTR_FLAG_LEVEL1,
    .dma_buf_count = 4,
    .dma_buf_len = 256,
    .use_apll = false
  };
  i2s_pin_config_t pins = {
    .bck_io_num = MIC_SCK_PIN,
    .ws_io_num = MIC_WS_PIN,
    .data_out_num = I2S_PIN_NO_CHANGE,
    .data_in_num = MIC_SD_PIN
  };
  i2s_driver_install(I2S_MIC_PORT, &cfg, 0, NULL);
  i2s_set_pin(I2S_MIC_PORT, &pins);
}

void initSpeakerI2S() {
  i2s_config_t cfg = {
    .mode = (i2s_mode_t)(I2S_MODE_MASTER | I2S_MODE_TX),
    .sample_rate = SAMPLE_RATE,
    .bits_per_sample = I2S_BITS_PER_SAMPLE_16BIT,
    .channel_format = I2S_CHANNEL_FMT_ONLY_LEFT,
    .communication_format = I2S_COMM_FORMAT_STAND_I2S,
    .intr_alloc_flags = ESP_INTR_FLAG_LEVEL1,
    .dma_buf_count = 4,
    .dma_buf_len = 256,
    .use_apll = false
  };
  i2s_pin_config_t pins = {
    .bck_io_num = SPK_BCLK_PIN,
    .ws_io_num = SPK_LRC_PIN,
    .data_out_num = SPK_DIN_PIN,
    .data_in_num = I2S_PIN_NO_CHANGE
  };
  i2s_driver_install(I2S_SPK_PORT, &cfg, 0, NULL);
  i2s_set_pin(I2S_SPK_PORT, &pins);
}

uint8_t* recordAudioWav(uint32_t recordMs, size_t &outLen) {
  size_t numSamples = (SAMPLE_RATE * recordMs) / 1000;
  size_t rawBytes = numSamples * sizeof(int32_t);

  int32_t* rawBuf = (int32_t*) ps_malloc(rawBytes);
  if (!rawBuf) {
    Serial.println("recordAudioWav: не вдалося виділити пам'ять для запису (rawBuf)!");
    outLen = 0;
    return nullptr;
  }

  size_t bytesRead = 0;
  i2s_read(I2S_MIC_PORT, rawBuf, rawBytes, &bytesRead, portMAX_DELAY);
  size_t samplesRead = bytesRead / sizeof(int32_t);
  size_t dataBytes = samplesRead * sizeof(int16_t);

  uint8_t* wavBuf = (uint8_t*) ps_malloc(44 + dataBytes);
  if (!wavBuf) {
    Serial.println("recordAudioWav: не вдалося виділити пам'ять для WAV (wavBuf)!");
    free(rawBuf);
    outLen = 0;
    return nullptr;
  }

  writeWavHeader(wavBuf, dataBytes, SAMPLE_RATE, 16, 1);

  int16_t* pcm16 = (int16_t*)(wavBuf + 44);
  int32_t peak = 0;
  for (size_t i = 0; i < samplesRead; i++) {
    int16_t s = (int16_t)(rawBuf[i] >> 14);
    pcm16[i] = s;
    if (abs(s) > peak) peak = abs(s);
  }

  Serial.printf("recordAudioWav: записано %u семплів (%lu мс), пікова амплітуда: %ld\n",
                (unsigned)samplesRead, (unsigned long)recordMs, (long)peak);
  if (peak < 200) {
    Serial.println("!!! Дуже низька амплітуда запису - перевірте, чи не сталось "
                    "щось саме тут (можливо, конфлікт з камерою/динаміком чи "
                    "нестача PSRAM), хоча окремий тест мікрофона працює.");
  }

  free(rawBuf);
  outLen = 44 + dataBytes;
  return wavBuf;
}

void writeWavHeader(uint8_t* buf, uint32_t dataBytes, uint32_t sampleRate,
                     uint16_t bitsPerSample, uint16_t channels) {
  uint32_t byteRate = sampleRate * channels * bitsPerSample / 8;
  uint16_t blockAlign = channels * bitsPerSample / 8;
  uint32_t chunkSize = 36 + dataBytes;

  memcpy(buf, "RIFF", 4);
  memcpy(buf + 4, &chunkSize, 4);
  memcpy(buf + 8, "WAVE", 4);
  memcpy(buf + 12, "fmt ", 4);
  uint32_t subChunk1Size = 16;
  memcpy(buf + 16, &subChunk1Size, 4);
  uint16_t audioFormat = 1; 
  memcpy(buf + 20, &audioFormat, 2);
  memcpy(buf + 22, &channels, 2);
  memcpy(buf + 24, &sampleRate, 4);
  memcpy(buf + 28, &byteRate, 4);
  memcpy(buf + 32, &blockAlign, 2);
  memcpy(buf + 34, &bitsPerSample, 2);
  memcpy(buf + 36, "data", 4);
  memcpy(buf + 40, &dataBytes, 4);
}

bool playWavFromStream(HTTPClient& http) {
  int len = http.getSize();
  if (len <= 44) return false;

  WiFiClient* stream = http.getStreamPtr();
  uint8_t* buf = (uint8_t*) ps_malloc(len);
  if (!buf) { Serial.println("Не вистачило памʼяті на відповідь"); return false; }

  size_t received = 0;
  unsigned long startMs = millis();
  while (received < (size_t)len && (millis() - startMs) < 15000) {
    if (stream->available()) {
      int chunk = stream->readBytes(buf + received, min((size_t)stream->available(), len - received));
      received += chunk;
    }
  }

  if (received > 44) {
    size_t bytesWritten = 0;
    i2s_write(I2S_SPK_PORT, buf + 44, received - 44, &bytesWritten, portMAX_DELAY);
  }

  free(buf);
  return received > 44;
}

void beep(int freqHz, int durationMs) {
  int numSamples = SAMPLE_RATE * durationMs / 1000;
  int16_t sample;
  size_t bytesWritten;
  for (int i = 0; i < numSamples; i++) {
    float t = (float)i / SAMPLE_RATE;
    sample = (int16_t)(3000 * sinf(2.0f * PI * freqHz * t));
    i2s_write(I2S_SPK_PORT, &sample, sizeof(sample), &bytesWritten, portMAX_DELAY);
  }
}

bool initCamera() {
  camera_config_t config;
  config.ledc_channel = LEDC_CHANNEL_0;
  config.ledc_timer = LEDC_TIMER_0;
  config.pin_d0 = Y2_GPIO_NUM;
  config.pin_d1 = Y3_GPIO_NUM;
  config.pin_d2 = Y4_GPIO_NUM;
  config.pin_d3 = Y5_GPIO_NUM;
  config.pin_d4 = Y6_GPIO_NUM;
  config.pin_d5 = Y7_GPIO_NUM;
  config.pin_d6 = Y8_GPIO_NUM;
  config.pin_d7 = Y9_GPIO_NUM;
  config.pin_xclk = XCLK_GPIO_NUM;
  config.pin_pclk = PCLK_GPIO_NUM;
  config.pin_vsync = VSYNC_GPIO_NUM;
  config.pin_href = HREF_GPIO_NUM;
  config.pin_sccb_sda = SIOD_GPIO_NUM;
  config.pin_sccb_scl = SIOC_GPIO_NUM;
  config.pin_pwdn = PWDN_GPIO_NUM;
  config.pin_reset = RESET_GPIO_NUM;
  config.xclk_freq_hz = 20000000;
  config.frame_size = FRAMESIZE_SVGA;
  config.pixel_format = PIXFORMAT_JPEG;
  config.grab_mode = CAMERA_GRAB_LATEST;
  config.fb_location = CAMERA_FB_IN_PSRAM;
  config.jpeg_quality = 10;
  config.fb_count = 2;

  if (esp_camera_init(&config) != ESP_OK) return false;

  sensor_t* s = esp_camera_sensor_get();
  if (s) {
    s->set_hmirror(s, 1);
    s->set_vflip(s, 1);
    s->set_sharpness(s, 2);      
    Serial.println("Камера: hmirror=1, vflip=1 (виправлення орієнтації)");
  } else {
    Serial.println("Увага: не вдалося отримати sensor_t для налаштування орієнтації");
  }

  return true;
}

void connectWiFi() {
  WiFi.mode(WIFI_STA);
  WiFi.setSleep(false);
  WiFi.setAutoReconnect(true);
  WiFi.begin(ssid, password);
  Serial.print("Підключення до Wi-Fi");
  int attempts = 0;
  while (WiFi.status() != WL_CONNECTED && attempts < 40) {
    delay(500);
    Serial.print(".");
    attempts++;
  }
  if (WiFi.status() == WL_CONNECTED) {
    Serial.println("\nWi-Fi підключено! IP: " + WiFi.localIP().toString());
    serverBase = "http://" + WiFi.gatewayIP().toString() + ":" + String(serverPort);
    Serial.println("Сервер Cortex: " + serverBase);
    heartbeat();
  } else {
    Serial.println("\nНе вдалося підключитись до Wi-Fi, спробую пізніше.");
  }
}

void heartbeat() {
  if (WiFi.status() != WL_CONNECTED || serverBase.length() == 0) return;
  HTTPClient http;
  http.begin(serverBase + "/api/health");
  http.setTimeout(1500);
  int code = http.GET();
  if (code != 200) Serial.printf("heartbeat: сервер Cortex не відповідає (%d)\n", code);
  http.end();
}
