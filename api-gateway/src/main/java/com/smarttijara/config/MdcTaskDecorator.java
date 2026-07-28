package com.smarttijara.config;

import java.util.Map;
import org.slf4j.MDC;
import org.springframework.core.task.TaskDecorator;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContext;
import org.springframework.security.core.context.SecurityContextHolder;

public class MdcTaskDecorator implements TaskDecorator {

    @Override
    public Runnable decorate(Runnable runnable) {
        Map<String, String> contextMap = MDC.getCopyOfContextMap();
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();

        return () -> {
            try {
                if (contextMap != null) {
                    MDC.setContextMap(contextMap);
                }
                if (authentication != null) {
                    SecurityContext taskSecurityContext = SecurityContextHolder.createEmptyContext();
                    taskSecurityContext.setAuthentication(authentication);
                    SecurityContextHolder.setContext(taskSecurityContext);
                }
                runnable.run();
            } finally {
                MDC.clear();
                SecurityContextHolder.clearContext();
            }
        };
    }
}
