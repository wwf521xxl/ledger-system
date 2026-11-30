package com.ledger.web;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;

import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * URL 级授权回归测试。
 *
 * <p>面试官最常问的一句是“老板账号能不能上传／员工能不能进管理后台”。
 * 这些规则写在 SecurityConfig 里，但一直没有测试兜住，改一行就可能悄悄放开。
 */
@SpringBootTest
@AutoConfigureMockMvc
@TestPropertySource(properties = {
        "spring.datasource.url=jdbc:h2:mem:securitytest;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1",
        "spring.datasource.username=sa",
        "spring.datasource.password=",
        "spring.jpa.hibernate.ddl-auto=create-drop",
        "spring.flyway.enabled=false",
        "app.upload-dir=target/test-uploads",
        "app.store-root=target/test-stores",
        "app.admin-password=admin123",
        "app.employee-password=employee123",
        "app.viewer-password=viewer123",
        "app.wecom-webhook="
})
class SecurityRulesTest {

    @Autowired MockMvc mvc;

    @Test
    @DisplayName("未登录访问明细接口应被重定向到登录页")
    void anonymousIsRedirectedToLogin() throws Exception {
        mvc.perform(get("/api/flows").param("month", "2026-01"))
                .andExpect(status().is3xxRedirection());
    }

    @Test
    @DisplayName("员工访问管理后台应被拒绝（403）")
    void employeeCannotOpenAdmin() throws Exception {
        mvc.perform(get("/admin").with(user("e1").roles("EMPLOYEE")))
                .andExpect(status().isForbidden());
    }

    @Test
    @DisplayName("老板（只读）不能调用上传查重接口（403）")
    void viewerCannotUseUploadApi() throws Exception {
        mvc.perform(get("/api/upload/check")
                        .param("storeId", "1")
                        .param("month", "2026-01")
                        .with(user("boss").roles("VIEWER")))
                .andExpect(status().isForbidden());
    }

    @Test
    @DisplayName("员工可以调用上传查重接口（不被 403 拦住）")
    void employeeCanUseUploadApi() throws Exception {
        mvc.perform(get("/api/upload/check")
                        .param("storeId", "1")
                        .param("month", "2026-01")
                        .with(user("e1").roles("EMPLOYEE")))
                .andExpect(status().isOk());
    }

    @Test
    @DisplayName("老板可以看只读看板，但不能进上传页")
    void viewerCanReadDashboardButNotUpload() throws Exception {
        mvc.perform(get("/boss").with(user("boss").roles("VIEWER")))
                .andExpect(status().isOk());
        mvc.perform(get("/upload").with(user("boss").roles("VIEWER")))
                .andExpect(status().isForbidden());
    }
}
