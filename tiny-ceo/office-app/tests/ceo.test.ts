import {test} from 'node:test';
import assert from 'node:assert/strict';
import {googleAuthorizationUrl} from '../src/ceo-api.ts';

test('CEO sign-in navigation accepts only the fixed HTTPS Google authorization route',()=>{
  const url='https://accounts.google.com/o/oauth2/v2/auth?client_id=example';
  assert.equal(googleAuthorizationUrl(url),url);
  for(const value of ['https://other.invalid/o/oauth2/v2/auth','http://accounts.google.com/o/oauth2/v2/auth',
    'https://accounts.google.com.other.invalid/o/oauth2/v2/auth','https://accounts.google.com/other',
    'javascript:alert(1)','https://attacker@accounts.google.com/o/oauth2/v2/auth',null])
    assert.equal(googleAuthorizationUrl(value),null);
});
