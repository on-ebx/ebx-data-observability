package com.on.ebx.observability.security;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.GetMapping;

import java.io.IOException;

/** /login/local: the sign-in page, where the built-in accounts sign in directly (older address, kept). */
@Controller
public class LocalLoginController {

    @GetMapping("/login/local")
    public void local(HttpServletRequest request, HttpServletResponse response) throws IOException {
        response.sendRedirect(request.getContextPath() + "/signin.html");
    }
}
