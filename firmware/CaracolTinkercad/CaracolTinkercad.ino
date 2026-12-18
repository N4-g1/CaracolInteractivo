// Demostración serial del Caracol Interactivo para Tinkercad Circuits.
// Potenciómetro en A0, LED con resistencia en D7 y piezo en D8.
// El Monitor serie reemplaza el enlace HC-05 durante esta demostración.
#include <string.h>

constexpr byte LED = 7;
constexpr byte PIEZO = 8;
constexpr byte POT = A0;
constexpr unsigned long LINK_TIMEOUT_MS = 3000;

char line[16];
byte length = 0;
bool discardLine = false;
bool armed = false;
bool manualHide = false;
bool alarm = false;
unsigned long heartbeatAt = 0;
unsigned long sequence = 0;
int level = 0;

void updateOutputs() {
  const bool nextAlarm = armed && level >= 512;
  if (nextAlarm && !alarm) tone(PIEZO, 1000, 140);
  if (!nextAlarm) noTone(PIEZO);
  alarm = nextAlarm;
  digitalWrite(LED, alarm ? HIGH : LOW);
}

void report() {
  Serial.print("T,");
  Serial.print(++sequence);
  Serial.print(',');
  Serial.print(level);
  Serial.print(',');
  Serial.print(!armed || manualHide || alarm);
  Serial.print(',');
  Serial.print(alarm);
  Serial.print(',');
  Serial.print(armed);
  Serial.write('\n');
}

void processLine() {
  if (strcmp(line, "INICIO") == 0) {
    armed = true;
    manualHide = false;
    heartbeatAt = millis();
    updateOutputs();
    Serial.print("LISTO\n");
  } else if (strcmp(line, "H") == 0) {
    if (armed) heartbeatAt = millis();
  } else {
    const char action = line[0];
    if ((action != 'E' && action != 'M') || line[1] != ',') return;
    unsigned long id = 0;
    for (byte i = 2; line[i] != '\0'; ++i) {
      if (i >= 7 || line[i] < '0' || line[i] > '9') return;
      id = id * 10 + line[i] - '0';
    }
    if (id == 0 || id > 60000) return;
    const char *result = "OK";
    if (!armed) result = "SEGURO";
    else if (action == 'M' && alarm) result = "RUIDO";
    else manualHide = action == 'E';
    Serial.print("A,");
    Serial.print(id);
    Serial.print(',');
    Serial.print(result);
    Serial.write('\n');
  }
  report();
}

void setup() {
  pinMode(LED, OUTPUT);
  pinMode(PIEZO, OUTPUT);
  Serial.begin(9600);
  Serial.print("BOOT\n");
}

void loop() {
  level = analogRead(POT);
  const bool expired = armed && millis() - heartbeatAt >= LINK_TIMEOUT_MS;
  if (expired) {
    armed = false;
    manualHide = false;
  }
  updateOutputs();
  if (expired) report();

  while (Serial.available()) {
    const int value = Serial.read();
    if (value == '\n') {
      if (!discardLine && length > 0) {
        line[length] = '\0';
        processLine();
      }
      length = 0;
      discardLine = false;
    } else if (value == '\r') {
      continue;
    } else if (value < 32 || value > 126 || length >= sizeof(line) - 1) {
      discardLine = true;
    } else if (!discardLine) {
      line[length++] = value;
    }
  }
}
