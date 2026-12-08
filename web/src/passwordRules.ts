// Mirrors the server rule (AuthService): 8+ characters, at most 72 UTF-8 bytes, upper, lower, digit and special.
export type PasswordRule = { id: string; label: string; met: boolean };

export function utf8Length(value: string): number {
  return new TextEncoder().encode(value).length;
}

export function passwordRules(password: string): PasswordRule[] {
  const bytes = utf8Length(password);
  return [
    { id: 'length', label: 'Ít nhất 8 ký tự', met: password.length >= 8 },
    { id: 'bytes', label: 'Tối đa 72 byte UTF-8', met: bytes <= 72 },
    { id: 'upper', label: 'Chữ hoa A–Z', met: /[A-Z]/.test(password) },
    { id: 'lower', label: 'Chữ thường a–z', met: /[a-z]/.test(password) },
    { id: 'digit', label: 'Chữ số 0–9', met: /[0-9]/.test(password) },
    { id: 'special', label: 'Ký tự đặc biệt', met: /[^A-Za-z0-9]/.test(password) },
  ];
}

export type PasswordStrength = { score: number; total: number; label: string; valid: boolean };

export function passwordStrength(password: string): PasswordStrength {
  const rules = passwordRules(password);
  const score = rules.filter(rule => rule.met).length;
  const valid = password.length > 0 && score === rules.length;
  let label = 'Chưa nhập';
  if (password) label = valid ? 'Đạt yêu cầu' : score <= 3 ? 'Yếu' : 'Chưa đủ';
  return { score, total: rules.length, label, valid };
}
