import { describe, it } from 'node:test'
import assert from 'node:assert/strict'
import { sha256Hex, solvePow } from './pow.js'

// 与服务端 Java MessageDigest 的输出逐字节对齐是硬要求: 对不上, 前端解出的一切 nonce 服务端都拒绝。
describe('sha256Hex', () => {
  it('空串向量', () => {
    assert.equal(sha256Hex(''),
      'e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855')
  })
  it('abc 向量(FIPS 180-4 例)', () => {
    assert.equal(sha256Hex('abc'),
      'ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad')
  })
  it('hello world 向量', () => {
    assert.equal(sha256Hex('hello world'),
      'b94d27b9934d3e08a52e52d7da7dabfac484efe37a5380ee9088f7ace2efcde9')
  })
  it('跨 64 字节块边界(55/56/64 字节)与独立实现一致', () => {
    // 长度恰好跨越填充边界是最容易错的分支, 用三个长度一起钉住(期望值来自 Node crypto)
    assert.equal(sha256Hex('a'.repeat(55)),
      '9f4390f8d30c2dd92ec9f095b65e2b9ae9b0a925a5258e241c9f1e910f734318')
    assert.equal(sha256Hex('a'.repeat(56)),
      'b35439a4ac6f0948b6d6f9e3c6af0f5f590ce20f1bde7090ef7970686ec6738a')
    assert.equal(sha256Hex('a'.repeat(64)),
      'ffe054fe7ae0cb6dc65c3af9b61d5209f439851db43d0ba5997337df154668eb')
  })
})

describe('solvePow', () => {
  it('解出的 nonce 满足前缀条件', async () => {
    const nonce = await solvePow('test-prefix', 2)
    assert.ok(sha256Hex(`test-prefix:${nonce}`).startsWith('00'))
  })
  it('难度 0 时立刻命中 nonce=0', async () => {
    assert.equal(await solvePow('p', 0), '0')
  })
})
