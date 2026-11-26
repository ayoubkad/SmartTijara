'use client';

import { useI18n } from '@/lib/i18n';

import { useState, type InputHTMLAttributes } from 'react';
import { Eye, EyeOff, Lock } from 'lucide-react';

export default function PasswordInput({ className = '', ...props }: Omit<InputHTMLAttributes<HTMLInputElement>, 'type'>) {
  const { t: translate } = useI18n();
  const [visible, setVisible] = useState(false);
  return (
    <div className="auth-input-wrap auth-password-wrap">
      <span className="auth-field-icon" aria-hidden="true"><Lock size={18} /></span>
      <input {...props} dir="ltr" type={visible ? 'text' : 'password'} className={`input-premium auth-input-with-icon auth-password-input ${className}`} />
      <button type="button" className="auth-password-toggle" disabled={props.disabled} aria-label={visible ? translate('auth.password.hide') : translate('auth.password.show')} aria-pressed={visible} aria-controls={props.id} onClick={() => setVisible(!visible)}>
        {visible ? <EyeOff size={18} aria-hidden="true" /> : <Eye size={18} aria-hidden="true" />}
      </button>
    </div>
  );
}
