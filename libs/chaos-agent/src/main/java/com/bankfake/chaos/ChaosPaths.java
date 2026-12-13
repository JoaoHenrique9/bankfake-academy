package com.bankfake.chaos;

import jakarta.servlet.http.HttpServletRequest;
import org.springframework.web.util.UrlPathHelper;

/** Classificação de caminhos a partir do path normalizado (sem parâmetros ";", decodificado, sem "//"). */
final class ChaosPaths {

    private static final UrlPathHelper PATHS = new UrlPathHelper();

    private ChaosPaths() {
    }

    static String normalized(HttpServletRequest request) {
        String path = PATHS.getPathWithinApplication(request);
        return path == null ? "" : path;
    }

    static boolean isChaos(HttpServletRequest request) {
        return isUnder(normalized(request), "/chaos");
    }

    static boolean isActuator(HttpServletRequest request) {
        return isUnder(normalized(request), "/actuator");
    }

    private static boolean isUnder(String path, String base) {
        return path.equals(base) || path.startsWith(base + "/");
    }
}
