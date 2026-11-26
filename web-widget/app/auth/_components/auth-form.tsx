'use client';

import { useI18n } from '@/lib/i18n';

import { useState, type ButtonHTMLAttributes, type InputHTMLAttributes, type ReactNode } from 'react';
import { AlertCircle, ArrowRight, Loader2 } from 'lucide-react';
import PasswordInput from './password-input';

type AuthFieldProps = Omit<InputHTMLAttributes<HTMLInputElement>, 'id'> & {
  id: string;
  label: string;
  icon?: ReactNode;
  error?: string;
  hint?: ReactNode;
  hintId?: string;
};

export function AuthField({ id, label, icon, error, hint, hintId, type = 'text', className = '', ...inputProps }: AuthFieldProps) {
  const { t: translate, formatNumber } = useI18n();
  const [nativeError, setNativeError] = useState('');
  const message = error || nativeError;
  const errorId = `${id}-error`;
  const helpId = hintId ?? `${id}-hint`;
  const describedBy = [inputProps['aria-describedby'], message ? errorId : hint ? helpId : null].filter(Boolean).join(' ') || undefined;
  const props = {
    ...inputProps,
    id,
    className: `${className} ${message ? 'input-premium--error' : ''}`.trim(),
    'aria-invalid': message ? true : inputProps['aria-invalid'],
    'aria-describedby': describedBy,
    onChange: (event: React.ChangeEvent<HTMLInputElement>) => {
      setNativeError('');
      inputProps.onChange?.(event);
    },
    onInvalid: (event: React.InvalidEvent<HTMLInputElement>) => {
      const input = event.currentTarget;
      setNativeError(input.validity.valueMissing
        ? 'auth.required'
        : input.validity.typeMismatch && type === 'email'
          ? 'auth.invalidEmail'
          : input.validity.tooShort
            ? 'auth.minLength'
            : 'auth.invalidValue');
      inputProps.onInvalid?.(event);
    },
  };

  return (
    <div className="auth-field">
      <label htmlFor={id} className="auth-label">{label}</label>
      {type === 'password' ? (
        <PasswordInput {...props} />
      ) : (
        <div className="auth-input-wrap">
          {icon && <span className="auth-field-icon" aria-hidden="true">{icon}</span>}
          <input {...props} dir={['email', 'tel', 'url', 'number'].includes(type) ? 'ltr' : 'auto'} type={type} className={`input-premium ${icon ? 'auth-input-with-icon' : ''} ${props.className}`} />
        </div>
      )}
      <div className="auth-field-feedback">
        {message ? (
          <p id={errorId} role="alert" className="auth-field-error text-rose-600"><AlertCircle size={14} aria-hidden="true" />{translate(message, { count: formatNumber(inputProps.minLength ?? 8) })}</p>
        ) : hint ? (
          <div id={helpId} className="auth-hint">{hint}</div>
        ) : null}
      </div>
    </div>
  );
}

type AuthButtonProps = ButtonHTMLAttributes<HTMLButtonElement> & {
  loading?: boolean;
  loadingLabel?: ReactNode;
  leadingIcon?: ReactNode;
  showArrow?: boolean;
};

export function AuthButton({ children, loading = false, loadingLabel, leadingIcon, showArrow = true, disabled, type = 'submit', className = '', ...props }: AuthButtonProps) {
  return (
    <button {...props} type={type} disabled={disabled || loading} aria-busy={loading} className={`auth-submit ${className}`}>
      {loading ? (
        <><Loader2 className="animate-spin" aria-hidden="true" />{loadingLabel ?? children}</>
      ) : (
        <>{leadingIcon}{children}{showArrow && <ArrowRight className="rtl:rotate-180" aria-hidden="true" />}</>
      )}
    </button>
  );
}
