package de.documan.config;

import org.springframework.context.event.EventListener;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.security.authentication.DisabledException;
import org.springframework.security.authentication.LockedException;
import org.springframework.security.authentication.event.AbstractAuthenticationFailureEvent;
import org.springframework.security.authentication.event.AuthenticationSuccessEvent;
import org.springframework.security.authentication.event.LogoutSuccessEvent;
import org.springframework.security.core.Authentication;
import org.springframework.security.web.authentication.WebAuthenticationDetails;
import org.springframework.stereotype.Component;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

import de.documan.repo.UserRepository;
import de.documan.service.ChangeLog;
import jakarta.servlet.http.HttpServletRequest;

/** Hält die letzte Anmeldung für die Benutzerliste fest und schreibt das Anmeldelog. */
@Component
public class LoginListener {

    public static final String LOGIN = "login";
    public static final String FAILED = "failed";
    public static final String LOGOUT = "logout";

    private final UserRepository users;
    private final ChangeLog changes;

    public LoginListener(UserRepository users, ChangeLog changes) {
        this.users = users;
        this.changes = changes;
    }

    @EventListener
    public void onLogin(AuthenticationSuccessEvent event) {
        users.touchLogin(event.getAuthentication().getName());
        record(event.getAuthentication(), LOGIN, "");
    }

    @EventListener
    public void onFailure(AbstractAuthenticationFailureEvent event) {
        String reason = switch (event.getException()) {
            case BadCredentialsException bad -> "Benutzername oder Passwort falsch";
            case DisabledException disabled -> "Konto nicht aktiv";
            case LockedException locked -> "Konto gesperrt";
            default -> event.getException().getClass().getSimpleName();
        };
        record(event.getAuthentication(), FAILED, reason);
    }

    @EventListener
    public void onLogout(LogoutSuccessEvent event) {
        record(event.getAuthentication(), LOGOUT, "");
    }

    private void record(Authentication authentication, String outcome, String detail) {
        String name = authentication == null || authentication.getName() == null ? "" : authentication.getName();
        String address = "";
        String agent = "";
        if (RequestContextHolder.getRequestAttributes() instanceof ServletRequestAttributes attributes) {
            HttpServletRequest request = attributes.getRequest();
            address = request.getRemoteAddr();
            agent = request.getHeader("User-Agent");
        } else if (authentication != null && authentication.getDetails() instanceof WebAuthenticationDetails web) {
            address = web.getRemoteAddress();
        }
        changes.login(name, outcome, detail, address == null ? "" : address, agent == null ? "" : agent);
    }
}
