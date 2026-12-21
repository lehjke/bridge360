package ru.bridge360;

public final class Bridge360Application {
    private Bridge360Application() {}

    public static void main(String[] args) throws Exception {
        Database database = new Database(requiredEnv("BRIDGE360_DB_URL"),
                requiredEnv("BRIDGE360_DB_USER"), requiredEnv("BRIDGE360_DB_PASSWORD"));
        String host = System.getenv().getOrDefault("BRIDGE360_HOST", "127.0.0.1");
        int port = Integer.parseInt(System.getenv().getOrDefault("BRIDGE360_PORT", "8080"));
        ApiServer server = new ApiServer(database, host, port);
        server.start();
        Runtime.getRuntime().addShutdownHook(new Thread(server::close));
        System.getLogger(Bridge360Application.class.getName()).log(System.Logger.Level.INFO,
                "Bridge360 запущен на {0}:{1}", host, Integer.toString(server.port()));
    }

    private static String requiredEnv(String name) {
        String value = System.getenv(name);
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException("Задайте переменную " + name);
        }
        return value;
    }
}
