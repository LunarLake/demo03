package com.wyc.demo03.template;

import com.wyc.demo03.entity.RuleVersion;
import com.wyc.demo03.service.RuleConfigService;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.mock.web.MockServletContext;
import org.thymeleaf.context.WebContext;
import org.thymeleaf.spring6.SpringTemplateEngine;
import org.thymeleaf.templateresolver.ClassLoaderTemplateResolver;
import org.thymeleaf.web.servlet.JakartaServletWebApplication;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Locale;

import static org.junit.jupiter.api.Assertions.assertTrue;

class RuleConfigRenderingTest {

    private static final LocalDateTime EFFECTIVE_FROM = LocalDateTime.of(2026, 10, 20, 9, 0);

    @Test
    void displaysEffectiveParamsButSubmitsLatestPublishedVersion() {
        RuleVersion effective = new RuleVersion();
        effective.setVersionNo(1);
        effective.setEffectiveFrom(EFFECTIVE_FROM);
        var latest = new RuleConfigService.VersionView(2L, 2, EFFECTIVE_FROM.plusHours(1), "调高阈值");

        String html = render(effective, latest, 93);

        assertTrue(html.contains("当前生效版本"));
        assertTrue(html.contains(">v1（2026-10-20 09:00）</span>"));
        assertTrue(html.contains("最新发布版本 <span>v2</span>"));
        assertTrue(html.contains("name=\"_baseVersion\" value=\"2\""));
        assertTrue(html.contains("name=\"AUTO_APPROVE_CREDIT\" value=\"93\""));
    }

    @Test
    void noEffectiveVersionUsesDefaultsAndKeepsLatestPublishedVersionAsBase() {
        var latest = new RuleConfigService.VersionView(1L, 1, EFFECTIVE_FROM, "初始化");

        String html = render(null, latest, 90);

        assertTrue(html.contains("当前生效版本 <span>无，表单使用默认参数</span>"));
        assertTrue(html.contains("最新发布版本 <span>v1</span>"));
        assertTrue(html.contains("name=\"_baseVersion\" value=\"1\""));
        assertTrue(html.contains("name=\"AUTO_APPROVE_CREDIT\" value=\"90\""));
    }

    @Test
    void noPublishedVersionUsesZeroAsBase() {
        String html = render(null, null, 90);

        assertTrue(html.contains("最新发布版本 <span>无</span>"));
        assertTrue(html.contains("name=\"_baseVersion\" value=\"0\""));
    }

    private static String render(RuleVersion effective, RuleConfigService.VersionView latest, int autoCredit) {
        var resolver = new ClassLoaderTemplateResolver();
        resolver.setPrefix("templates/");
        resolver.setSuffix(".html");
        resolver.setCharacterEncoding("UTF-8");
        var engine = new SpringTemplateEngine();
        engine.setTemplateResolver(resolver);

        var servletContext = new MockServletContext();
        var request = new MockHttpServletRequest(servletContext);
        request.getSession().setAttribute("role", "ADMIN");
        request.getSession().setAttribute("name", "管理员");
        var exchange = JakartaServletWebApplication.buildApplication(servletContext)
                .buildExchange(request, new MockHttpServletResponse());
        var context = new WebContext(exchange, Locale.SIMPLIFIED_CHINESE);
        context.setVariable("_csrf", "token");
        context.setVariable("version", effective);
        context.setVariable("latestVersion", latest);
        context.setVariable("history", latest == null ? List.of() : List.of(latest));
        context.setVariable("params", List.of(new RuleConfigService.ParamView(
                "AUTO_APPROVE_CREDIT", "自动通过线", "分", 0, 100, 90, autoCredit, "信用阈值")));
        return engine.process("rule-config", context).replaceAll("\\s+", " ");
    }
}
