use prost::Message;
use std::io;
use tokio::io::{AsyncRead, AsyncReadExt, AsyncWrite, AsyncWriteExt};

pub async fn read<R: AsyncRead + Unpin, T: Message + Default>(input: &mut R) -> io::Result<T> {
    let length = input.read_u32().await? as usize;
    if length == 0 || length > stari_protocol::MAX_FRAME {
        return Err(io::Error::new(
            io::ErrorKind::InvalidData,
            "invalid frame length",
        ));
    }
    let mut bytes = vec![0; length];
    input.read_exact(&mut bytes).await?;
    T::decode(bytes.as_slice()).map_err(|e| io::Error::new(io::ErrorKind::InvalidData, e))
}

pub async fn write<W: AsyncWrite + Unpin, T: Message>(
    output: &mut W,
    message: &T,
) -> io::Result<()> {
    let bytes = message.encode_to_vec();
    if bytes.is_empty() || bytes.len() > stari_protocol::MAX_FRAME {
        return Err(io::Error::new(
            io::ErrorKind::InvalidData,
            "outgoing frame length",
        ));
    }
    output.write_u32(bytes.len() as u32).await?;
    output.write_all(&bytes).await?;
    output.flush().await
}

#[cfg(test)]
mod tests {
    use super::*;
    use stari_protocol::wire::{Request, request};
    #[tokio::test]
    async fn framing_rejects_allocation_attack_and_truncation() {
        for bytes in [&[0, 4, 0, 1][..], &[0, 0, 0, 0][..], &[0, 0, 0, 8, 1][..]] {
            assert!(read::<_, Request>(&mut &bytes[..]).await.is_err());
        }
    }
    #[tokio::test]
    async fn multiple_frames_do_not_interleave() {
        let (mut a, mut b) = tokio::io::duplex(1024);
        let message = Request {
            id: 256,
            expected_revision: None,
            body: Some(request::Body::GetState(true)),
        };
        write(&mut a, &message).await.unwrap();
        write(&mut a, &message).await.unwrap();
        assert_eq!(read::<_, Request>(&mut b).await.unwrap(), message);
        assert_eq!(read::<_, Request>(&mut b).await.unwrap(), message);
    }
}
