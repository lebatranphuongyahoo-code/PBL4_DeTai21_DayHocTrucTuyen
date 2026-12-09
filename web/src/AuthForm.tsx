import React, { useState } from 'react';
import { passwordRules, passwordStrength } from './passwordRules';

export type FieldErrors = Record<string, string>;
export type AuthValues = { username: string; password: string; confirmPassword: string; displayName: string };

type Props = {
  register: boolean;
  busy: boolean;
  fieldErrors: FieldErrors;
  message: string;
  success: boolean;
  onSubmit: (values: AuthValues) => void;
};

function FieldError({ id, text }: { id: string; text?: string }) {
  return (
    <small className="field-error" id={id} role={text ? 'alert' : undefined}>
      {text ?? ''}
    </small>
  );
}

/** Login / register form with per-field server errors, a show-password toggle and a password checklist. */
export function AuthForm({ register, busy, fieldErrors, message, success, onSubmit }: Props) {
  const [password, setPassword] = useState('');
  const [confirm, setConfirm] = useState('');
  const [shown, setShown] = useState(false);
  const strength = passwordStrength(password);
  const rules = passwordRules(password);
  const mismatch = register && confirm !== '' && confirm !== password ? 'Mật khẩu nhập lại chưa khớp.' : undefined;
  const confirmError = fieldErrors.confirmPassword ?? mismatch;

  function describe(name: string, error?: string) {
    return {
      'aria-invalid': error ? true : undefined,
      'aria-describedby': name + '-error',
    };
  }

  function submit(event: React.FormEvent<HTMLFormElement>) {
    event.preventDefault();
    const data = new FormData(event.currentTarget);
    onSubmit({
      username: String(data.get('username') ?? ''),
      displayName: String(data.get('displayName') ?? ''),
      password,
      confirmPassword: confirm,
    });
  }

  return (
    <form onSubmit={submit} noValidate={false}>
      <fieldset disabled={busy}>
        {register && (
          <label>
            Họ và tên
            <input
              name="displayName"
              autoComplete="name"
              required
              minLength={2}
              maxLength={80}
              placeholder="Nguyễn Văn An"
              {...describe('displayName', fieldErrors.displayName)}
            />
            <FieldError id="displayName-error" text={fieldErrors.displayName} />
          </label>
        )}
        <label>
          Tên tài khoản
          <input
            name="username"
            autoComplete="username"
            required
            minLength={3}
            maxLength={32}
            placeholder="vd: nguyenvanan"
            {...describe('username', fieldErrors.username)}
          />
          <FieldError id="username-error" text={fieldErrors.username} />
        </label>
        <label>
          Mật khẩu
          <span className="password-field">
            <input
              name="password"
              type={shown ? 'text' : 'password'}
              autoComplete={register ? 'new-password' : 'current-password'}
              required
              placeholder="Nhập mật khẩu"
              value={password}
              onChange={event => setPassword(event.target.value)}
              {...describe('password', fieldErrors.password)}
            />
            <button
              type="button"
              className="password-toggle"
              aria-pressed={shown}
              aria-label={shown ? 'Ẩn mật khẩu' : 'Hiện mật khẩu'}
              onClick={() => setShown(value => !value)}
            >
              {shown ? 'Ẩn' : 'Hiện'}
            </button>
          </span>
          <FieldError id="password-error" text={fieldErrors.password} />
        </label>
        {register && (
          <>
            <label>
              Nhập lại mật khẩu
              <input
                name="confirmPassword"
                type={shown ? 'text' : 'password'}
                autoComplete="new-password"
                required
                placeholder="Nhập lại mật khẩu"
                value={confirm}
                onChange={event => setConfirm(event.target.value)}
                {...describe('confirmPassword', confirmError)}
              />
              <FieldError id="confirmPassword-error" text={confirmError} />
            </label>
            <div className="password-strength" data-valid={strength.valid}>
              <progress max={strength.total} value={strength.score} aria-label="Độ mạnh mật khẩu" />
              <span>{strength.label}</span>
            </div>
            <ul className="password-checklist" aria-label="Yêu cầu mật khẩu">
              {rules.map(rule => (
                <li key={rule.id} className={rule.met ? 'met' : ''}>
                  {rule.met ? '✓' : '○'} {rule.label}
                </li>
              ))}
            </ul>
            <div className="notice">
              <span>
                <strong>Quyền tài khoản</strong>
                Tài khoản mới bắt đầu với vai trò học viên. Admin có thể cấp quyền giảng viên sau khi đăng ký.
              </span>
            </div>
          </>
        )}
        <button className="primary-button" type="submit">
          <span>{busy ? 'Đang xử lý…' : register ? 'Tạo tài khoản' : 'Đăng nhập'}</span>
          <span className="button-arrow">→</span>
        </button>
      </fieldset>
      <p className={`form-message ${success ? 'success' : ''}`} role="alert">
        {message}
      </p>
    </form>
  );
}
