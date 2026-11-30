package com.ledgerpay.auth.api.validation;

import java.util.List;

import com.ledgerpay.auth.domain.PasswordPolicy;

import jakarta.validation.ConstraintValidator;
import jakarta.validation.ConstraintValidatorContext;

/**
 * Connects {@link StrongPassword} to the rule in {@link PasswordPolicy}. The rule itself lives in
 * the domain; this class only translates its answer into a validation message.
 */
public class PasswordPolicyValidator implements ConstraintValidator<StrongPassword, String> {

    @Override
    public boolean isValid(String password, ConstraintValidatorContext context) {
        List<String> missing = PasswordPolicy.violations(password);
        if (missing.isEmpty()) {
            return true;
        }
        // Replace the generic default message with one that says exactly what is missing.
        context.disableDefaultConstraintViolation();
        context.buildConstraintViolationWithTemplate("must contain " + String.join(", ", missing))
                .addConstraintViolation();
        return false;
    }
}
