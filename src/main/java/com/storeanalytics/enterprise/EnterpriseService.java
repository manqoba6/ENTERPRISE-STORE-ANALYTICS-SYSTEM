package com.storeanalytics.enterprise;

import com.storeanalytics.audit.AuditService;
import com.storeanalytics.common.ConflictException;
import com.storeanalytics.common.PageResponse;
import com.storeanalytics.common.ResourceNotFoundException;
import com.storeanalytics.enterprise.EnterpriseDtos.CreateRequest;
import com.storeanalytics.enterprise.EnterpriseDtos.Response;
import com.storeanalytics.enterprise.EnterpriseDtos.UpdateRequest;
import com.storeanalytics.user.AppUser;
import com.storeanalytics.user.Role;
import com.storeanalytics.user.UserRepository;
import java.util.Locale;
import org.springframework.data.domain.Pageable;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class EnterpriseService {

    private final EnterpriseRepository enterprises;
    private final UserRepository users;
    private final PasswordEncoder encoder;

    private final AuditService audit;

    public EnterpriseService(EnterpriseRepository enterprises, UserRepository users, PasswordEncoder encoder, AuditService audit) {
        this.audit = audit;
        this.enterprises = enterprises;
        this.users = users;
        this.encoder = encoder;
    }

    /** Creates the enterprise and its first Enterprise Administrator in one transaction. */
    @Transactional
    public Response create(CreateRequest request) {
        String email = normaliseEmail(request.email());
        String registrationNumber = blankToNull(request.registrationNumber());
        String adminEmail = normaliseEmail(request.admin().email());

        if (enterprises.existsByEmail(email)) {
            throw new ConflictException("An enterprise with this email already exists.");
        }
        if (registrationNumber != null && enterprises.existsByRegistrationNumber(registrationNumber)) {
            throw new ConflictException("An enterprise with this registration number already exists.");
        }
        if (users.existsByEmail(adminEmail)) {
            throw new ConflictException("A user with the administrator email already exists.");
        }

        Enterprise enterprise = new Enterprise();
        enterprise.setName(request.name().trim());
        enterprise.setRegistrationNumber(registrationNumber);
        enterprise.setEmail(email);
        enterprise.setPhone(blankToNull(request.phone()));
        if (request.currencyCode() != null) {
            enterprise.setCurrencyCode(request.currencyCode());
        }
        enterprise = enterprises.save(enterprise);

        AppUser admin = new AppUser();
        admin.setEnterpriseId(enterprise.getId());
        admin.setFullName(request.admin().fullName().trim());
        admin.setEmail(adminEmail);
        admin.setPasswordHash(encoder.encode(request.admin().password()));
        admin.setRole(Role.ENTERPRISE_ADMIN);
        admin.setActive(true);
        users.save(admin);

        audit.log("ENTERPRISE_CREATED", "ENTERPRISE", enterprise.getId(), "name=" + enterprise.getName() + ", admin=" + adminEmail);
        return Response.from(enterprise);
    }

    @Transactional(readOnly = true)
    public PageResponse<Response> list(Pageable pageable) {
        return PageResponse.from(enterprises.findAll(pageable), Response::from);
    }

    @Transactional(readOnly = true)
    public Response get(Long id) {
        return Response.from(find(id));
    }

    @Transactional
    public Response update(Long id, UpdateRequest request) {
        Enterprise enterprise = find(id);
        String email = normaliseEmail(request.email());
        String registrationNumber = blankToNull(request.registrationNumber());

        if (enterprises.existsByEmailAndIdNot(email, id)) {
            throw new ConflictException("An enterprise with this email already exists.");
        }
        if (registrationNumber != null && enterprises.existsByRegistrationNumberAndIdNot(registrationNumber, id)) {
            throw new ConflictException("An enterprise with this registration number already exists.");
        }

        enterprise.setName(request.name().trim());
        enterprise.setRegistrationNumber(registrationNumber);
        enterprise.setEmail(email);
        enterprise.setPhone(blankToNull(request.phone()));
        enterprise.setStatus(request.status());
        Enterprise saved = enterprises.save(enterprise);
        audit.log("ENTERPRISE_UPDATED", "ENTERPRISE", saved.getId(), "name=" + saved.getName() + ", status=" + saved.getStatus());
        return Response.from(saved);
    }

    private Enterprise find(Long id) {
        return enterprises.findById(id).orElseThrow(() -> new ResourceNotFoundException("Enterprise not found."));
    }

    private static String normaliseEmail(String email) {
        return email.trim().toLowerCase(Locale.ROOT);
    }

    private static String blankToNull(String s) {
        return s == null || s.isBlank() ? null : s.trim();
    }
}
