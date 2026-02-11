import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;

public class Main {
    public static void main(String[] args) {
        MySqlUsernameAvailabilityChecker checker = new MySqlUsernameAvailabilityChecker(
                System.getenv("DB_URL"),
                System.getenv("DB_USER"),
                System.getenv("DB_PASSWORD")
        );
        checker.initializeSchema();
        runCli(checker);
    }

    private static void runCli(UsernameAvailabilityChecker checker) {
        java.util.Scanner scanner = new java.util.Scanner(System.in);
        System.out.println("Username Availability Checker");
        System.out.println("Commands: check <name> | suggest <name> | register <name> | top | exit");

        while (true) {
            System.out.print("> ");
            if (!scanner.hasNextLine()) {
                break;
            }
            String line = scanner.nextLine().trim();
            if (line.isEmpty()) {
                continue;
            }

            String[] parts = line.split("\\s+", 2);
            String command = parts[0].toLowerCase(java.util.Locale.ROOT);
            String arg = parts.length > 1 ? parts[1].trim() : "";

            switch (command) {
                case "check" -> {
                    if (arg.isEmpty()) {
                        System.out.println("Usage: check <username>");
                        break;
                    }
                    boolean available = checker.checkAvailability(arg);
                    System.out.println(arg + " -> " + (available ? "available" : "taken"));
                }
                case "suggest" -> {
                    if (arg.isEmpty()) {
                        System.out.println("Usage: suggest <username>");
                        break;
                    }
                    System.out.println("Suggestions: " + checker.suggestAlternatives(arg));
                }
                case "register" -> {
                    if (arg.isEmpty()) {
                        System.out.println("Usage: register <username>");
                        break;
                    }
                    checker.register(arg);
                    System.out.println("Registered: " + arg);
                }
                case "top" -> System.out.println("Most attempted: " + checker.getMostAttempted());
                case "exit" -> {
                    System.out.println("Bye.");
                    return;
                }
                default -> System.out.println("Unknown command. Try: check, suggest, register, top, exit.");
            }
        }
    }
}

class UsernameAvailabilityChecker {
    protected static final int MAX_SUGGESTIONS = 5;

    private final Map<String, Integer> usernameToUserId = new HashMap<>();
    private final Map<String, Integer> attemptFrequency = new HashMap<>();
    private int nextUserId = 1;
    private final Object lock = new Object();

    public boolean checkAvailability(String username) {
        String normalized = normalize(username);
        synchronized (lock) {
            attemptFrequency.put(normalized, attemptFrequency.getOrDefault(normalized, 0) + 1);
            return !usernameToUserId.containsKey(normalized);
        }
    }

    public void register(String username) {
        String normalized = normalize(username);
        synchronized (lock) {
            usernameToUserId.putIfAbsent(normalized, nextUserId++);
        }
    }

    public List<String> suggestAlternatives(String username) {
        String normalized = normalize(username);
        Set<String> candidates = new LinkedHashSet<>();
        addNumberSuffixes(candidates, normalized);
        addDotVariants(candidates, normalized);
        addCharacterSwap(candidates, normalized);

        List<String> available = new ArrayList<>(MAX_SUGGESTIONS);
        synchronized (lock) {
            for (String candidate : candidates) {
                if (!usernameToUserId.containsKey(candidate)) {
                    available.add(candidate);
                    if (available.size() == MAX_SUGGESTIONS) {
                        break;
                    }
                }
            }
        }
        return available;
    }

    public AttemptStat getMostAttempted() {
        synchronized (lock) {
            String topName = null;
            int topCount = 0;
            for (Map.Entry<String, Integer> entry : attemptFrequency.entrySet()) {
                if (entry.getValue() > topCount) {
                    topName = entry.getKey();
                    topCount = entry.getValue();
                }
            }
            if (topName == null) {
                return new AttemptStat("", 0);
            }
            return new AttemptStat(topName, topCount);
        }
    }

    protected void addNumberSuffixes(Set<String> candidates, String base) {
        for (int i = 1; i <= 10; i++) {
            candidates.add(base + i);
        }
    }

    protected void addDotVariants(Set<String> candidates, String base) {
        if (base.contains("_")) {
            candidates.add(base.replace('_', '.'));
        }
        candidates.add(base + ".official");
    }

    protected void addCharacterSwap(Set<String> candidates, String base) {
        if (base.length() > 2) {
            candidates.add(base.substring(0, 1) + "_" + base.substring(1));
        }
    }

    protected String normalize(String username) {
        return username.trim().toLowerCase(Locale.ROOT);
    }
}

record AttemptStat(String username, int attempts) {
}

class MySqlUsernameAvailabilityChecker extends UsernameAvailabilityChecker {
    private final String url;
    private final String user;
    private final String password;

    public MySqlUsernameAvailabilityChecker(String url, String user, String password) {
        if (url == null || url.isBlank()) {
            this.url = "jdbc:mysql://localhost:3306/social";
        } else {
            this.url = url;
        }
        this.user = user == null ? "root" : user;
        this.password = password == null ? "" : password;
    }

    public void initializeSchema() {
        try (Connection connection = openConnection();
             Statement statement = connection.createStatement()) {
            statement.executeUpdate(
                    "CREATE TABLE IF NOT EXISTS users (" +
                            "id INT AUTO_INCREMENT PRIMARY KEY," +
                            "username VARCHAR(64) NOT NULL UNIQUE" +
                            ")"
            );
            statement.executeUpdate(
                    "CREATE TABLE IF NOT EXISTS username_attempts (" +
                            "username VARCHAR(64) PRIMARY KEY," +
                            "attempts INT NOT NULL" +
                            ")"
            );
        } catch (SQLException exception) {
            throw new IllegalStateException("Failed to initialize schema.", exception);
        }
    }

    @Override
    public boolean checkAvailability(String username) {
        String normalized = normalize(username);
        incrementAttempts(normalized);
        return !isTaken(normalized);
    }

    @Override
    public void register(String username) {
        String normalized = normalize(username);
        try (Connection connection = openConnection();
             PreparedStatement statement = connection.prepareStatement(
                     "INSERT IGNORE INTO users (username) VALUES (?)")) {
            statement.setString(1, normalized);
            statement.executeUpdate();
        } catch (SQLException exception) {
            throw new IllegalStateException("Failed to register username.", exception);
        }
    }

    @Override
    public List<String> suggestAlternatives(String username) {
        String normalized = normalize(username);
        Set<String> candidates = new LinkedHashSet<>();
        addNumberSuffixes(candidates, normalized);
        addDotVariants(candidates, normalized);
        addCharacterSwap(candidates, normalized);

        List<String> available = new ArrayList<>(MAX_SUGGESTIONS);
        for (String candidate : candidates) {
            if (!isTaken(candidate)) {
                available.add(candidate);
                if (available.size() == MAX_SUGGESTIONS) {
                    break;
                }
            }
        }
        return available;
    }

    @Override
    public AttemptStat getMostAttempted() {
        try (Connection connection = openConnection();
             PreparedStatement statement = connection.prepareStatement(
                     "SELECT username, attempts FROM username_attempts ORDER BY attempts DESC LIMIT 1");
             ResultSet resultSet = statement.executeQuery()) {
            if (resultSet.next()) {
                return new AttemptStat(resultSet.getString("username"), resultSet.getInt("attempts"));
            }
            return new AttemptStat("", 0);
        } catch (SQLException exception) {
            throw new IllegalStateException("Failed to fetch most attempted username.", exception);
        }
    }

    private void incrementAttempts(String username) {
        try (Connection connection = openConnection();
             PreparedStatement insert = connection.prepareStatement(
                     "INSERT INTO username_attempts (username, attempts) VALUES (?, 1) " +
                             "ON DUPLICATE KEY UPDATE attempts = attempts + 1")) {
            insert.setString(1, username);
            insert.executeUpdate();
        } catch (SQLException exception) {
            throw new IllegalStateException("Failed to update attempts.", exception);
        }
    }

    private boolean isTaken(String username) {
        try (Connection connection = openConnection();
             PreparedStatement statement = connection.prepareStatement(
                     "SELECT 1 FROM users WHERE username = ?")) {
            statement.setString(1, username);
            try (ResultSet resultSet = statement.executeQuery()) {
                return resultSet.next();
            }
        } catch (SQLException exception) {
            throw new IllegalStateException("Failed to check availability.", exception);
        }
    }

    private Connection openConnection() throws SQLException {
        return DriverManager.getConnection(url, user, password);
    }
}
