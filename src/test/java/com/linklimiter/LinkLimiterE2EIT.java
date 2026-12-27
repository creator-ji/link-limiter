package com.linklimiter;

import static org.junit.jupiter.api.Assertions.*;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;

class LinkLimiterE2EIT {

  @Test
  void fullUserScenario_createGoAndExhaustLimit() throws Exception {
    String dockerImage = System.getProperty("docker.image");

    List<String> command = new ArrayList<>();
    if (dockerImage != null && !dockerImage.isBlank()) {
      command.add("docker");
      command.add("run");
      command.add("--rm");
      command.add("-i");
      command.add(dockerImage);
    } else {
      Path jar = Path.of("target", "link-limiter-1.0-SNAPSHOT.jar");
      assertTrue(jar.toFile().exists(), "JAR not built: " + jar.toAbsolutePath());
      command.add("java");
      command.add("-jar");
      command.add(jar.toString());
    }

    ProcessBuilder pb = new ProcessBuilder(command);
    pb.redirectErrorStream(true);
    Process process = pb.start();

    try (BufferedWriter in =
            new BufferedWriter(
                new OutputStreamWriter(process.getOutputStream(), StandardCharsets.UTF_8));
        BufferedReader out =
            new BufferedReader(
                new InputStreamReader(process.getInputStream(), StandardCharsets.UTF_8))) {

      // Ждём главное меню
      String menu = readUntil(out, "Выберите действие", 30_000);
      assertTrue(menu.contains("Link Limiter"), "Главное меню не появилось:\n" + menu);

      // 1. Создать короткую ссылку
      in.write("1\n");
      in.flush();
      String askUuid = readUntil(out, "uuid", 15_000);
      assertTrue(askUuid.toLowerCase().contains("uuid"), "Не запрошен UUID:\n" + askUuid);

      // Пустой UUID = новый пользователь
      in.write("\n");
      in.flush();
      String askUrl = readUntil(out, "url", 15_000);
      assertTrue(askUrl.toLowerCase().contains("url"), "Не запрошен URL:\n" + askUrl);

      in.write("https://example.com/e2e\n");
      in.flush();
      String askLimit = readUntil(out, "лимит", 15_000);
      assertTrue(askLimit.toLowerCase().contains("лимит"), "Не запрошен лимит:\n" + askLimit);

      in.write("1\n"); // лимит переходов = 1
      in.flush();

      // После ввода лимита приложение печатает короткую ссылку и/или UUID
      String created = readUntil(out, "Выберите действие", 15_000);
      String code = extractCode(created);
      assertNotNull(code, "Не удалось извлечь короткий код из вывода:\n" + created);

      // 2. Первый переход (разрешён)
      in.write("2\n");
      in.flush();
      String askCode = readUntil(out, "код", 15_000);
      assertTrue(
          askCode.toLowerCase().contains("код") || askCode.toLowerCase().contains("clck.ru"),
          "Не запрошен код для перехода:\n" + askCode);

      in.write(code + "\n");
      in.flush();
      String afterFirst = readUntil(out, "Выберите действие", 15_000);
      assertTrue(
          afterFirst.toLowerCase().contains("example.com")
              || afterFirst.toLowerCase().contains("переход")
              || afterFirst.toLowerCase().contains("успешн"),
          "Ожидался успешный первый переход, получено:\n" + afterFirst);

      // 3. Второй переход должен быть отклонён (лимит = 1)
      in.write("2\n");
      in.flush();
      String askCode2 = readUntil(out, "код", 15_000);
      assertTrue(
          askCode2.toLowerCase().contains("код") || askCode2.toLowerCase().contains("clck.ru"),
          "Не запрошен код для второго перехода:\n" + askCode2);

      in.write(code + "\n");
      in.flush();
      String afterSecond = readUntil(out, "Выберите действие", 15_000);
      String lower = afterSecond.toLowerCase();
      assertTrue(
          lower.contains("лимит")
              || lower.contains("исчерпан")
              || lower.contains("превыш")
              || lower.contains("недоступ")
              || lower.contains("ошибк")
              || lower.contains("запрещ"),
          "Ожидался отказ по лимиту, получено:\n" + afterSecond);

      // 4. Выход
      in.write("0\n");
      in.flush();
    } finally {
      if (!process.waitFor(10, TimeUnit.SECONDS)) {
        process.destroyForcibly();
      }
    }
  }

  /**
   * Читает stdout построчно, пока не встретит строку, содержащую marker (без учёта регистра), либо
   * не истечёт таймаут. Возвращает весь прочитанный текст.
   */
  private String readUntil(BufferedReader out, String marker, long timeoutMs) throws IOException {
    StringBuilder sb = new StringBuilder();
    long deadline = System.currentTimeMillis() + timeoutMs;
    String markerLower = marker.toLowerCase();
    while (System.currentTimeMillis() < deadline) {
      if (out.ready()) {
        String line = out.readLine();
        if (line == null) break;
        sb.append(line).append('\n');
        if (line.toLowerCase().contains(markerLower)) {
          return sb.toString();
        }
      } else {
        try {
          Thread.sleep(50);
        } catch (InterruptedException e) {
          Thread.currentThread().interrupt();
          break;
        }
      }
    }
    return sb.toString();
  }

  /**
   * Извлекает короткий код из вывода. Поддерживает форматы: - clck.ru/abc123 - Код: abc123 -
   * Короткая ссылка: ...
   */
  private String extractCode(String output) {
    // 1. Поиск clck.ru/<code>
    Matcher m = Pattern.compile("clck\\.ru/([A-Za-z0-9]+)").matcher(output);
    if (m.find()) {
      return m.group(1);
    }

    // 2. Поиск "Код: <code>"
    for (String line : output.split("\n")) {
      String t = line.trim();
      if (t.startsWith("Код:") || t.toLowerCase().startsWith("code:")) {
        String[] parts = t.split(":", 2);
        if (parts.length == 2 && !parts[1].trim().isEmpty()) {
          return parts[1].trim();
        }
      }
    }

    // 3. Поиск "Короткая ссылка: <url>"
    for (String line : output.split("\n")) {
      String t = line.trim();
      if (t.toLowerCase().contains("короткая ссылка")) {
        int slash = t.lastIndexOf('/');
        if (slash >= 0 && slash < t.length() - 1) {
          return t.substring(slash + 1).trim();
        }
      }
    }

    return null;
  }
}
