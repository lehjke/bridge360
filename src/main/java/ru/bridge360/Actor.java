package ru.bridge360;

import org.springframework.http.HttpStatus;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.userdetails.User;
import org.springframework.web.server.ResponseStatusException;

import java.util.List;

public final class Actor extends User {
    private final long id;
    private final Long companyId;
    private final boolean recruiter;

    Actor(long id, String username, String passwordHash, String role, Long companyId) {
        super(username, passwordHash, List.of(new SimpleGrantedAuthority("ROLE_" + role)));
        this.id = id;
        this.companyId = companyId;
        this.recruiter = "RECRUITER".equals(role);
    }

    public long id() {
        return id;
    }

    public Long companyId() {
        return companyId;
    }

    public boolean isRecruiter() {
        return recruiter;
    }

    public void requireRecruiter() {
        if (!recruiter) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Действие доступно рекрутеру");
        }
    }
}
