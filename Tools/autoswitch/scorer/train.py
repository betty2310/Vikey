"""Fits the scorer's two formulas on what type.cpp saw and writes them into AutoSwitch.bin (needs PyTorch).

  train.py AUTOSWITCH.bin INPUTS.f32...

The first formula gives the log odds that the writer meant the Vietnamese form. The second one gives what the next word adds to them."""
import sys, numpy as np, torch, torch.nn as nn
import pack

FIRST, NEXT = pack.INPUTS; UNKNOWN = 14; NEXT_MOST = 5      # UNKNOWN: the first formula's input for letters that are in no word list; NEXT_MOST: as in AutoSwitchScorer.h
PLAIN = 4      # plain letters inside Vietnamese text are rare (1 unclear word in 300), so each one counts this many times; the formula's last number takes it out again
EPOCHS, BATCH, RATE = 40, 2048, 9e-3

def read(path):
    """Inputs, right answers and weights. Letters in no word list almost always mean Vietnamese: one such word in ten stands for all of them."""
    rows = np.memmap(path, np.float32, 'r').reshape(-1, 2 + FIRST + NEXT); pick = np.random.RandomState(0); out = []
    for i in range(0, len(rows), 500_000):
        x = np.array(rows[i:i + 500_000]); easy = (x[:, 2 + UNKNOWN] == 1) & (x[:, 0] == 1); keep = ~easy | (pick.rand(len(x)) < .1)
        out.append(np.column_stack([np.where(easy, 10, np.where(x[:, 0] == 0, PLAIN, 1)), x])[keep].astype(np.float32))
    return np.concatenate(out)

def fit(x, y, weight, before=None):
    """A formula for x, on top of the first one's log odds when there are some. Returns its numbers as pack.py writes them, and its log odds for x."""
    torch.manual_seed(0); mean, spread = x.mean(0), x.std(0) + 1e-6; n = len(x)
    x, y, weight = torch.tensor((x - mean) / spread), torch.tensor(y), torch.tensor(weight)
    net = nn.Sequential(nn.Linear(x.shape[1], pack.UNITS), nn.ReLU(), nn.Linear(pack.UNITS, 1)); optimizer = torch.optim.AdamW(net.parameters(), lr=RATE / 3, weight_decay=1e-4)
    rate = torch.optim.lr_scheduler.OneCycleLR(optimizer, max_lr=RATE, total_steps=EPOCHS * (n // BATCH) + 1)
    odds = lambda i: net(x[i]).squeeze(1) if before is None else before[i] + NEXT_MOST * torch.tanh(net(x[i]).squeeze(1) / NEXT_MOST)
    for _ in range(EPOCHS):
        for i in torch.randperm(n)[:n // BATCH * BATCH].split(BATCH):
            loss = (nn.functional.binary_cross_entropy_with_logits(odds(i), y[i], reduction='none') * weight[i]).sum() / weight[i].sum()
            optimizer.zero_grad(); loss.backward(); optimizer.step(); rate.step()
    with torch.no_grad(): return np.concatenate([mean, spread] + [p.detach().numpy().ravel() for p in net.parameters()]), odds(slice(None))

if __name__ == '__main__':
    data = np.concatenate([read(p) for p in sys.argv[2:]]); weight, y, has_next = data[:, 0], data[:, 1], data[:, 2] == 1
    first, odds = fit(data[:, 3:3 + FIRST], y, weight)
    second, _ = fit(data[has_next, 3 + FIRST:], y[has_next], weight[has_next], odds[torch.tensor(has_next)])
    first[-1] += np.log(PLAIN); pack.set_formulas(sys.argv[1], [first, second]); print(f'{sys.argv[1]}: {len(data)} words, {int((y == 0).sum())} of them plain letters')
