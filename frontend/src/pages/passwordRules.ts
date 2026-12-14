/** Client-side hints that mirror the server's PasswordPolicy. The server is still the authority. */
export const PASSWORD_HINT = 'At least 10 characters, not a common password and not containing the name part of your email.';

export function passwordProblem(password: string, confirm: string): string | null {
  if (password.length < 10) return 'Password must be at least 10 characters.';
  if (new Set(password).size < 5) return 'Password is too repetitive.';
  if (password !== confirm) return 'The two passwords do not match.';
  return null;
}
