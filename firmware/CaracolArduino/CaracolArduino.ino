#include <avr/wdt.h>
#include <stdio.h>
#include <string.h>

// Arduino Uno. RX D0 <- HC-05 TX, TX D1 -> divisor de voltaje -> HC-05 RX.
HardwareSerial &radio = Serial;
// 1088AS: los ánodos forman las filas. Cada columna lleva una resistencia.
constexpr uint8_t ROWS[8] = {2, 3, 4, 5, 6, 7, 8, 9};
constexpr uint8_t COLUMNS[8] = {10, 11, 12, 13, A0, A1, A2, A3};
constexpr uint8_t BUZZER = A5;
constexpr uint8_t POT = A4;
constexpr bool PASSIVE_BUZZER = true;
constexpr unsigned int BUZZER_HZ = 1000;
constexpr uint16_t THRESHOLD = 512;
constexpr unsigned long HEARTBEAT_TIMEOUT = 3000;
constexpr unsigned long BEEP_MS = 140;
constexpr unsigned long ROW_US = 1000;
constexpr unsigned long FRAME_MS = 150;

const uint8_t WALK[][8] = {
  {0x00, 0x00, 0x50, 0x7C, 0x72, 0x2A, 0x1F, 0x00},
  {0x00, 0x00, 0xA0, 0xF8, 0xE4, 0x54, 0x3E, 0x00}
};
const uint8_t SCARED[][8] = {
  {0x00, 0x00, 0x01, 0x1C, 0xA2, 0xAA, 0x1C, 0x00},
  {0x00, 0x00, 0x82, 0x39, 0x44, 0x54, 0x38, 0x00}
};
const uint8_t ALERT[][8] = {
  {0x00, 0x00, 0x50, 0x7C, 0x72, 0x2A, 0x1F, 0x00},
  {0x00, 0xA1, 0xA1, 0xF8, 0xE5, 0x54, 0x3E, 0x00}
};
const uint8_t HIDE[][8] = {
  {0x00, 0x50, 0x50, 0x7C, 0x72, 0x2A, 0x1F, 0x00},
  {0x00, 0xA0, 0xA0, 0xF8, 0xE4, 0x54, 0x3E, 0x00},
  {0x00, 0x00, 0x88, 0x7C, 0x72, 0x2A, 0x1F, 0x00},
  {0x00, 0x00, 0x00, 0x5C, 0x72, 0x2A, 0x1E, 0x00}
};
const uint8_t SHELL[8] = {0x00, 0x00, 0x00, 0x38, 0x44, 0x54, 0x38, 0x00};

bool armed = false;
bool manualHide = false;
bool hidden = true;
bool alarm = false;
bool beeping = false;
unsigned long lastHeartbeat = 0;
unsigned long beepStartedAt = 0;
unsigned long animationStartedAt = 0;
unsigned long rowStartedAt = 0;
uint8_t activeRow = 7;
const uint8_t *displayFrame = SHELL;
unsigned long sequence = 0;
uint16_t raw = 0;
struct OfflineSample {
  unsigned long sequence;
  unsigned long takenAt;
  uint16_t level;
};
constexpr uint8_t OFFLINE_CAPACITY = 32;
OfflineSample offline[OFFLINE_CAPACITY];
uint8_t offlineHead = 0;
uint8_t offlineCount = 0;
unsigned long lastOfflineSample = 0;
char inputLine[64];
uint8_t inputSize = 0;
bool discardLine = false;

// Stop a watchdog left active by a watchdog reset before the sketch initializes.
void clearWatchdog() __attribute__((naked, used, section(".init3")));
void clearWatchdog() {
  MCUSR = 0;
  wdt_disable();
}

const uint8_t *animationFrame(unsigned long now) {
  if (!armed) return SHELL;
  const unsigned long frame = (now - animationStartedAt) / FRAME_MS;
  if (alarm) {
    // Tres ciclos de aviso antes de alternar los cuadros del caracol asustado.
    return frame < 6 ? ALERT[frame % 2] : SCARED[frame % 2];
  }
  if (hidden) return frame < 4 ? HIDE[frame] : SHELL;
  return WALK[frame % 2];
}

void refreshMatrix(unsigned long now) {
  const unsigned long ticks = micros();
  if (ticks - rowStartedAt < ROW_US) return;
  digitalWrite(ROWS[activeRow], LOW);
  activeRow = (activeRow + 1) % 8;
  if (activeRow == 0) displayFrame = animationFrame(now);
  const uint8_t pixels = displayFrame[activeRow];
  // Las columnas apagadas quedan en alta impedancia y sin pull-up.
  for (uint8_t col = 0; col < 8; ++col) {
    const bool on = pixels & (0x80 >> col);
    pinMode(COLUMNS[col], on ? OUTPUT : INPUT);
  }
  digitalWrite(ROWS[activeRow], HIGH);
  rowStartedAt = ticks;
}

void stopBuzzer() {
  if (PASSIVE_BUZZER) noTone(BUZZER);
  digitalWrite(BUZZER, LOW);
}

void safeState() {
  armed = false;
  manualHide = false;
  hidden = true;
  alarm = false;
  beeping = false;
  stopBuzzer();
  displayFrame = SHELL;
}

void updateOutputs(unsigned long now) {
  if (!armed) return;
  const bool newAlarm = raw >= THRESHOLD;
  if (newAlarm && !alarm) {
    beepStartedAt = now;
    beeping = true;
    if (PASSIVE_BUZZER) tone(BUZZER, BUZZER_HZ, BEEP_MS);
    else digitalWrite(BUZZER, HIGH);
  }
  if (beeping && (!newAlarm || now - beepStartedAt >= BEEP_MS)) {
    beeping = false;
    stopBuzzer();
  }
  const bool nextHidden = manualHide || newAlarm;
  if (newAlarm != alarm || nextHidden != hidden) animationStartedAt = now;
  alarm = newAlarm;
  hidden = nextHidden;
}

void sendLine(const char *line) {
  radio.print(line);
  radio.write('\n');
}

void sendReading() {
  char response[64];
  snprintf(response, sizeof(response), "T,%lu,%u,%u,%u,%u", ++sequence,
      static_cast<unsigned int>(raw), static_cast<unsigned int>(hidden),
      static_cast<unsigned int>(alarm), static_cast<unsigned int>(armed));
  sendLine(response);
}

void captureOffline(unsigned long now) {
  if (armed || now - lastOfflineSample < 1000) return;
  lastOfflineSample = now;
  offline[offlineHead] = {++sequence, now, raw};
  offlineHead = (offlineHead + 1) % OFFLINE_CAPACITY;
  if (offlineCount < OFFLINE_CAPACITY) ++offlineCount;
}

void sendOfflineReading(unsigned long now) {
  if (offlineCount == 0 || radio.availableForWrite() < 32) return;
  const uint8_t oldest = (offlineHead + OFFLINE_CAPACITY - offlineCount) % OFFLINE_CAPACITY;
  const OfflineSample &sample = offline[oldest];
  char response[32];
  snprintf(response, sizeof(response), "B,%lu,%u,%lu", sample.sequence,
      static_cast<unsigned int>(sample.level), now - sample.takenAt);
  sendLine(response);
  --offlineCount;
}

void sendAck(uint16_t id, const char *result) {
  char response[29];
  snprintf(response, sizeof(response), "A,%u,%s", id, result);
  sendLine(response);
}

uint16_t parseCommandId(const char *digits) {
  unsigned long id = 0;
  for (uint8_t n = 0; digits[n] != '\0'; ++n) {
    if (n >= 5 || digits[n] < '0' || digits[n] > '9') return 0;
    id = id * 10 + (digits[n] - '0');
  }
  return id <= 60000 ? static_cast<uint16_t>(id) : 0;
}

void processLine(const char *line) {
  const unsigned long now = millis();
  if (strcmp(line, "INICIO") == 0) {
    safeState();
    raw = analogRead(POT);
    lastHeartbeat = now;
    armed = true;
    updateOutputs(now);
    sendLine("LISTO");
    sendReading();
    return;
  }
  if (strcmp(line, "H") == 0) {
    if (armed) lastHeartbeat = now;
    sendReading();
    if (armed) sendOfflineReading(now);
    return;
  }
  const char command = line[0];
  if ((command != 'E' && command != 'M') || line[1] != ',') return;
  const uint16_t id = parseCommandId(line + 2);
  if (id == 0) return;

  if (!armed) {
    sendAck(id, "SEGURO");
  } else if (command == 'M' && raw >= THRESHOLD) {
    sendAck(id, "RUIDO");
  } else {
    manualHide = command == 'E';
    updateOutputs(now);
    sendAck(id, "OK");
  }
  sendReading();
}

void checkSerial() {
  // Bound work per loop so a continuous serial stream cannot starve fail-safe checks.
  for (uint8_t n = 0; n < 16 && radio.available(); ++n) {
    const int value = radio.read();
    if (value == '\n') {
      if (!discardLine && inputSize > 0) {
        inputLine[inputSize] = '\0';
        processLine(inputLine);
      }
      inputSize = 0;
      discardLine = false;
    } else if (value < 32 || value > 126 || inputSize >= sizeof(inputLine) - 1) {
      discardLine = true;
    } else if (!discardLine) {
      inputLine[inputSize++] = static_cast<char>(value);
    }
  }
}

void setup() {
  for (uint8_t i = 0; i < 8; ++i) {
    digitalWrite(ROWS[i], LOW);
    pinMode(ROWS[i], OUTPUT);
    digitalWrite(COLUMNS[i], LOW);
    pinMode(COLUMNS[i], INPUT);
  }
  pinMode(BUZZER, OUTPUT);
  safeState();
  radio.begin(9600);
  sendLine("BOOT");
  wdt_enable(WDTO_2S);
}

void loop() {
  wdt_reset();
  const unsigned long now = millis();
  raw = analogRead(POT);
  if (armed && now - lastHeartbeat >= HEARTBEAT_TIMEOUT) {
    safeState();
    sendReading();
  }
  updateOutputs(now);
  captureOffline(now);
  refreshMatrix(now);
  checkSerial();
}
